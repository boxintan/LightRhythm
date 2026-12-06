package com.example.lightrhythm.detection
import com.example.lightrhythm.model.*
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class AsyncMoireMonitorTest {
    private class Manual: Executor {
        val tasks=ArrayDeque<Runnable>()
        override fun execute(command:Runnable) {tasks.addLast(command)}
        fun finish()=tasks.removeFirst().run()
    }
    private fun frame(time:Long,stream:Long)=LumaFrame(time,256,256,ByteBuffer.allocate(256*256),256,streamId=stream)
    private fun result(f:LumaFrame)=RealtimeMoireResult(f.timestampNs,f.streamId,f.region,
        RealtimeMoireStatus.NO_CLEAR_MOIRE,emptyList(),52,52,true,f.timestampNs)
    @Test fun oneJobIsAdmittedAndBusyFramesAreNotCopiedOrQueued() {
        val executor=Manual();val worker=AsyncMoireMonitor(executor,::result)
        worker.reset(7);var copies=0
        assertTrue(worker.submit(0,7){copies++;frame(0,7)})
        assertFalse(worker.submit(250_000_000,7){copies++;frame(250_000_000,7)})
        assertEquals(1,copies);assertEquals(1,executor.tasks.size)
        assertNull(worker.latest(0,7));executor.finish()
        assertNotNull(worker.latest(250_000_000,7));worker.close()
    }
    @Test fun oldStreamCompletionIsDiscardedAndCannotReactivateTheStream() {
        val executor=Manual();val worker=AsyncMoireMonitor(executor,::result)
        worker.reset(1);worker.submit(0,1){frame(0,1)};worker.reset(2);executor.finish()
        assertNull(worker.latest(1,2))
        assertFalse(worker.submit(250_000_000,1){error("Old stream must not copy")})
        assertTrue(worker.submit(250_000_000,2){frame(250_000_000,2)})
        executor.finish();assertNotNull(worker.latest(300_000_000,2));worker.close()
    }
    @Test fun rateLimitAndResultAgeAreBasedOnSourceTimestamps() {
        val executor=Manual();val worker=AsyncMoireMonitor(executor,::result)
        worker.reset(3);worker.submit(1_000_000_000,3){frame(1_000_000_000,3)};executor.finish()
        assertFalse(worker.submit(1_100_000_000,3){error("Rate limited")})
        assertNull(worker.latest(999_999_999,3))
        assertNull(worker.latest(3_000_000_000,3))
        assertNotNull(worker.latest(1_300_000_000,3));worker.close()
    }
    @Test fun copyFailureAndKernelFailureCannotLeaveAStuckWorkerOrInventAPositive() {
        val executor=Manual();val worker=AsyncMoireMonitor(executor,{error("Failure")})
        worker.reset(4)
        assertThrows(IllegalStateException::class.java){worker.submit(0,4){error("Copy failure")}}
        assertTrue(worker.submit(0,4){frame(0,4)});executor.finish()
        assertEquals(RealtimeMoireStatus.INSUFFICIENT_DATA,worker.latest(1,4)!!.status)
        assertFalse(worker.latest(1,4)!!.isSuspected);worker.close()
    }
    @Test fun closingDiscardsPendingCompletionAndRejectsFurtherCopies() {
        val executor=Manual();val worker=AsyncMoireMonitor(executor,::result)
        worker.reset(1);worker.submit(0,1){frame(0,1)};worker.close();executor.finish()
        assertNull(worker.latest(1,1));assertFalse(worker.submit(1,1){error("Closed")})
    }
}
