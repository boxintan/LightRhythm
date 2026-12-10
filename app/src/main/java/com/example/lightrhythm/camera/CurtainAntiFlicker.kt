package com.example.lightrhythm.camera

import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.SystemClock
import android.util.Log
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.core.CameraControl
import androidx.camera.core.ImageProxy
import com.example.lightrhythm.model.FrameRegion
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal enum class AntiFlickerState {
    UNAVAILABLE, READY, SCANNING, LOCKED, NO_IMPROVEMENT, INTERRUPTED, PAUSED
}

internal data class AntiFlickerStatus(
    val state: AntiFlickerState,
    val exposureNs: Long? = null,
)

/** Capture metadata may arrive before or after the analyzer receives the matching image. */
internal class FlickerCaptureResults : CameraCaptureSession.CaptureCallback() {
    data class Frame(val exposure: FlickerExposure, val automatic: Boolean)
    private val frames = LinkedHashMap<Long, Frame>()

    override fun onCaptureCompleted(
        session: CameraCaptureSession,
        request: CaptureRequest,
        result: TotalCaptureResult,
    ) {
        val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        val time = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
        val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
        val frame = result.get(CaptureResult.SENSOR_FRAME_DURATION) ?: return
        val mode = result.get(CaptureResult.CONTROL_AE_MODE) ?: return
        if (time <= 0 || iso <= 0 || frame < time) return
        record(timestamp, Frame(FlickerExposure(time, iso, frame), mode != CaptureResult.CONTROL_AE_MODE_OFF))
    }

    fun record(timestamp: Long, frame: Frame) {
        synchronized(frames) {
            frames[timestamp] = frame
            if (frames.size > 24) frames.remove(frames.keys.first())
        }
    }

    fun take(timestamp: Long): Frame? = synchronized(frames) { frames.remove(timestamp) }
}

/** Monitors the original preview and runs a sweep when bands recur. */
internal class CurtainAntiFlicker(
    private val control: CameraControl,
    private val exposureRange: LongRange,
    private val isoRange: IntRange,
    private val results: FlickerCaptureResults,
    private val worker: ScheduledExecutorService,
    private val main: Executor,
    private val cameraActive: () -> Boolean,
    private val report: (AntiFlickerStatus) -> Unit,
) {
    private enum class ExposureUse { READY, SCANNING, PREPARING_CAPTURE, CAPTURING }

    private data class Window(val crop: FrameRegion, val region: FrameRegion, val revision: Long)
    private data class Sample(val timestamp: Long, val reading: FlickerReading)
    private data class Measurement(val actual: FlickerExposure, val reading: FlickerReading)
    private class Step(
        val target: FlickerExposure?,
        val complete: (Measurement?) -> Unit,
    ) {
        val measurements = ArrayList<Measurement>(3)
        var settling = 2
    }

    @Volatile private var step: Step? = null
    private var timeout: ScheduledFuture<*>? = null
    private var window: Window? = null
    private var held: FlickerReading? = null
    private var lastCheckNs = 0L
    private var changedReadings = 0
    private var enabled = true
    private var observedStream: Long? = null
    private val trigger = FlickerScanTrigger()
    private val exposureUse = AtomicReference(ExposureUse.READY)
    private val pending = ArrayDeque<Sample>()
    private val scanning: Boolean get() = exposureUse.get() == ExposureUse.SCANNING
    val changingExposure: Boolean get() = when (exposureUse.get()) {
        ExposureUse.SCANNING, ExposureUse.PREPARING_CAPTURE -> true
        else -> false
    }
    var exposureRevision = 0L
        private set

    fun toggle() {
        if (!cameraActive()) return
        if (enabled && !reserveExposureUpdate()) return
        enabled = !enabled
        trigger.reset()
        lastCheckNs = 0
        if (enabled) postStatus(AntiFlickerStatus(AntiFlickerState.READY))
        else restoreAutomatic(AntiFlickerState.PAUSED)
    }

    /** Main thread. A shutter press can take priority over an unfinished sweep. */
    fun reserveCapture(onReady: ((() -> Unit)?) -> Unit) {
        val previous = exposureUse.getAndUpdate {
            when (it) {
                ExposureUse.READY -> ExposureUse.CAPTURING
                ExposureUse.SCANNING -> ExposureUse.PREPARING_CAPTURE
                else -> it
            }
        }
        when (previous) {
            ExposureUse.READY -> onReady(::releaseCapture)
            ExposureUse.SCANNING -> {
                val requested = SystemClock.elapsedRealtime()
                worker.execute {
                    cancelSweep()
                    val status = if (enabled) AntiFlickerState.INTERRUPTED else AntiFlickerState.PAUSED
                    main.execute {
                        if (cameraActive()) prepareAutomaticCapture(requested, status, onReady)
                        else onReady(null)
                    }
                }
            }
            else -> onReady(null)
        }
    }

    private fun releaseCapture() {
        exposureUse.compareAndSet(ExposureUse.CAPTURING, ExposureUse.READY)
    }

    private fun prepareAutomaticCapture(
        requested: Long, status: AntiFlickerState, onReady: ((() -> Unit)?) -> Unit,
    ) {
        var completed = false
        fun complete(applied: Boolean) {
            if (completed) return
            completed = true
            if (!applied || !cameraActive()) {
                // The activity restarts the session instead of capturing with trial exposure settings.
                onReady(null)
                return
            }
            if (exposureUse.compareAndSet(ExposureUse.PREPARING_CAPTURE, ExposureUse.CAPTURING)) {
                report(AntiFlickerStatus(status))
                Log.i("CurtainAntiFlicker", "sweep interrupted for capture after ${SystemClock.elapsedRealtime() - requested} ms")
                onReady(::releaseCapture)
            }
        }
        val applied = try {
            clearCaptureOptions()
        } catch (_: Exception) {
            complete(false)
            return
        }
        val deadline = worker.schedule({ main.execute {
            if (!applied.isDone) complete(false)
        } }, EXPOSURE_STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        applied.addListener({
            deadline.cancel(false)
            complete(runCatching { applied.get() }.isSuccess)
        }, main)
    }

    private fun startSweep(window: Window) {
        if (!exposureUse.compareAndSet(ExposureUse.READY, ExposureUse.SCANNING)) return
        this.window = window
        trigger.markAttempted()
        postStatus(AntiFlickerStatus(AntiFlickerState.SCANNING))
        // Exposure is already automatic here. Collect evidence from the live request.
        measure(null, applyOptions = false) { baseline ->
            if (baseline == null || !baseline.reading.hasBands) {
                restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
            } else {
                val candidates = ArrayDeque(FlickerMeter.candidates(baseline.actual, exposureRange, isoRange))
                tryNext(baseline, candidates, null)
            }
        }
    }

    fun inspect(image: ImageProxy, crop: Rect, selection: CurtainFrameSelection, editing: Boolean) {
        val use = exposureUse.get()
        if (!enabled || use == ExposureUse.CAPTURING || use == ExposureUse.PREPARING_CAPTURE) return
        val measuring = step
        val locked = held
        val bounds = FrameRegion(crop.left, crop.top, crop.right, crop.bottom)
        val activeWindow = window
        if (activeWindow != null && (activeWindow.crop != bounds || activeWindow.revision != selection.revision)) {
            trigger.reset()
            restoreAutomatic(AntiFlickerState.READY)
            return
        }
        if (editing) return
        val timestamp = image.imageInfo.timestamp
        val checkInterval = if (locked != null) 300_000_000L else 150_000_000L
        if (measuring == null && timestamp - lastCheckNs < checkInterval) return
        val currentWindow = activeWindow ?: (selection.sensorRegion ?: CurtainRegion.Default)
            .inscribedLumaRegion(bounds)?.let { Window(bounds, it, selection.revision) } ?: return
        val planes = image.planes
        if (planes.size < 3) return
        val (y, u, v) = planes.map { FlickerPlane(it.buffer, it.rowStride, it.pixelStride) }
        val reading = FlickerMeter.read(y, u, v, currentWindow.region)
        if (measuring == null) {
            lastCheckNs = timestamp
            if (locked != null) {
                changedReadings = if (reading?.consistentWith(locked) == true) 0 else changedReadings + 1
                if (changedReadings >= 3) {
                    trigger.reset()
                    restoreAutomatic(AntiFlickerState.READY)
                }
            } else {
                if (observedStream != selection.streamId) {
                    observedStream = selection.streamId
                    trigger.reset()
                }
                if (trigger.observe(reading?.hasBands == true)) startSweep(currentWindow)
            }
            return
        }
        if (reading != null) {
            pending.addLast(Sample(timestamp, reading))
            if (pending.size > 6) pending.removeFirst()
        }
        val samples = pending.iterator()
        while (step === measuring && samples.hasNext()) {
            val sample = samples.next()
            val frame = results.take(sample.timestamp) ?: continue
            samples.remove()
            val target = measuring.target
            val accepted = if (target == null) frame.automatic
                else !frame.automatic && target.matches(frame.exposure)
            if (!accepted) continue
            if (measuring.settling > 0) {
                measuring.settling--
                continue
            }
            measuring.measurements.add(Measurement(frame.exposure, sample.reading))
            if (measuring.measurements.size == 3) {
                val middle = measuring.measurements.sortedBy { it.reading.score }[1]
                finish(measuring, middle)
            }
        }
    }

    private fun tryNext(
        baseline: Measurement,
        candidates: ArrayDeque<FlickerExposure>,
        best: Measurement?,
        refining: Boolean = false,
    ) {
        val candidate = candidates.pollFirst()
        if (candidate != null) {
            measure(candidate) { measured ->
                val winner = if (measured != null && measured.reading.improves(baseline.reading) &&
                    (best == null || measured.reading.score < best.reading.score)) measured else best
                if (winner != null && winner.reading.score <= .012) candidates.clear()
                tryNext(baseline, candidates, winner, refining)
            }
        } else if (best == null) {
            restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
        } else if (!refining && best.reading.hasBands) {
            val nearby = FlickerMeter.candidates(baseline.actual, exposureRange, isoRange, around = best.actual)
            tryNext(baseline, ArrayDeque(nearby), best, refining = true)
        } else {
            // Confirm the baseline still describes the same scene before applying manual exposure.
            measure(null) { repeated ->
                if (repeated != null && repeated.reading.consistentWith(baseline.reading)) {
                    verify(best.actual, repeated.reading)
                } else restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
            }
        }
    }

    private fun verify(exposure: FlickerExposure, baseline: FlickerReading) {
        measure(exposure) { verified ->
            if (verified != null && verified.reading.improves(baseline)) {
                held = verified.reading
                exposureRevision++
                changedReadings = 0
                lastCheckNs = 0L
                Log.i("CurtainAntiFlicker", "verified exposureNs=${verified.actual.timeNs} " +
                    "colorBands=${baseline.colorBands}->${verified.reading.colorBands} " +
                    "lumaBands=${baseline.bands}->${verified.reading.bands}")
                if (exposureUse.compareAndSet(ExposureUse.SCANNING, ExposureUse.READY)) {
                    postStatus(AntiFlickerStatus(AntiFlickerState.LOCKED, verified.actual.timeNs))
                }
            } else restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
        }
    }

    private fun measure(
        exposure: FlickerExposure?, applyOptions: Boolean = true, complete: (Measurement?) -> Unit,
    ) {
        val measuring = Step(exposure, complete)
        step = measuring
        pending.clear()
        timeout = worker.schedule({ finish(measuring, null) }, EXPOSURE_STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!applyOptions) return
        main.execute {
            if (cameraActive() && scanning && step === measuring) {
                if (exposure == null) clearCaptureOptions()
                else control.applyCamera2InteropAsync {
                    captureRequest[CaptureRequest.CONTROL_AE_MODE] = CaptureRequest.CONTROL_AE_MODE_OFF
                    captureRequest[CaptureRequest.SENSOR_EXPOSURE_TIME] = exposure.timeNs
                    captureRequest[CaptureRequest.SENSOR_SENSITIVITY] = exposure.iso
                    captureRequest[CaptureRequest.SENSOR_FRAME_DURATION] = exposure.frameNs
                }
            }
        }
    }

    private fun finish(measuring: Step, measurement: Measurement?) {
        if (step !== measuring) return
        step = null
        pending.clear()
        timeout?.cancel(false)
        if (cameraActive() && scanning) measuring.complete(measurement)
    }

    private fun restoreAutomatic(state: AntiFlickerState) {
        if (!reserveExposureUpdate()) return
        cancelSweep()
        main.execute {
            if (!cameraActive() || !scanning) return@execute
            val applied = clearCaptureOptions()
            applied.addListener({
                if (cameraActive() && runCatching { applied.get() }.isSuccess &&
                    exposureUse.compareAndSet(ExposureUse.SCANNING, ExposureUse.READY)) {
                    report(AntiFlickerStatus(state))
                }
            }, main)
        }
    }

    private fun cancelSweep() {
        held = null
        window = null
        step = null
        pending.clear()
        timeout?.cancel(false)
        exposureRevision++
    }

    private fun reserveExposureUpdate(): Boolean = exposureUse.get() == ExposureUse.SCANNING ||
        exposureUse.compareAndSet(ExposureUse.READY, ExposureUse.SCANNING)

    /** When stopping the session, also detach the metadata callback from the camera control. */
    fun clearCaptureOptions(detach: Boolean = false) =
        control.applyCamera2InteropAsync {
            clearCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE)
            clearCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME)
            clearCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY)
            clearCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION)
            if (detach) repeatingCaptureCallback = null
        }

    private fun postStatus(status: AntiFlickerStatus) = main.execute {
        if (cameraActive()) report(status)
    }
}

private const val EXPOSURE_STEP_TIMEOUT_MS = 650L
