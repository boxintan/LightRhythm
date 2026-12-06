package com.example.lightrhythm.detection

import com.example.lightrhythm.model.LumaFrame
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** One in-flight photo-detector job, no pending-frame queue. The snapshot supplier runs
 * synchronously ONLY after admission and must return owned pixels, not a borrowed camera plane.
 * Detection then runs off the preview thread. Old-stream completions cannot publish results.
 */
class AsyncMoireMonitor(
    executor: Executor? = null,
    private val analyze: (LumaFrame) -> RealtimeMoireResult = RealtimeMoireMonitor()::analyze,
    private val minSubmitIntervalNs: Long = 200_000_000,
    private val maxResultAgeNs: Long = 1_500_000_000,
): AutoCloseable {
    private val ownsExecutor=executor==null
    private val executor=executor ?: Executors.newSingleThreadExecutor {r->Thread(r,"LightRhythm-moire").apply {isDaemon=true}}
    private val closed=AtomicBoolean(false)
    private val busy=AtomicBoolean(false)
    private val generation=AtomicLong()
    private val stream=AtomicLong(Long.MIN_VALUE)
    private val result=AtomicReference<RealtimeMoireResult?>()
    @Volatile private var lastSubmitted: Long? = null

    init {require(minSubmitIntervalNs>0 && maxResultAgeNs>=minSubmitIntervalNs)}

    fun reset(streamId: Long) {
        generation.incrementAndGet();stream.set(streamId);lastSubmitted=null;result.set(null)
    }

    fun submit(timestampNs: Long,streamId: Long,snapshot: ()->LumaFrame): Boolean {
        if(closed.get() || stream.get()!=streamId) return false
        val previous=lastSubmitted
        if(previous!=null && timestampNs-previous<minSubmitIntervalNs) return false
        if(!busy.compareAndSet(false,true)) return false
        val version=generation.get()
        try {
            val frame=snapshot()
            require(frame.timestampNs==timestampNs && frame.streamId==streamId)
            if(closed.get() || version!=generation.get() || stream.get()!=streamId) {busy.set(false);return false}
            lastSubmitted=timestampNs
            executor.execute {
                try {
                    val detected=try {analyze(frame)} catch (_: Exception) {
                        RealtimeMoireResult(frame.timestampNs,frame.streamId,frame.region,
                            RealtimeMoireStatus.INSUFFICIENT_DATA,emptyList(),0,116,false,null)
                    }
                    if(!closed.get() && version==generation.get() && stream.get()==streamId) result.set(detected)
                } finally {busy.set(false)}
            }
            return true
        } catch(exception: Exception) {
            busy.set(false)
            throw exception
        }
    }

    fun latest(timestampNs: Long,streamId: Long): RealtimeMoireResult? {
        if(closed.get() || stream.get()!=streamId) return null
        return result.get()?.takeIf {
            val observed=it.latestObservationTimestampNs ?: it.timestampNs
            it.streamId==streamId && timestampNs-observed in 0..maxResultAgeNs
        }
    }

    override fun close() {
        closed.set(true);generation.incrementAndGet();result.set(null)
        if(ownsExecutor) (executor as ExecutorService).shutdownNow()
    }
}
