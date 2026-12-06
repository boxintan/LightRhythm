package com.example.lightrhythm.camera

import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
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

internal enum class AntiFlickerState {
    UNAVAILABLE, READY, SCANNING, LOCKED, NO_IMPROVEMENT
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
        synchronized(frames) {
            frames[timestamp] = Frame(FlickerExposure(time, iso, frame), mode != CaptureResult.CONTROL_AE_MODE_OFF)
            if (frames.size > 24) frames.remove(frames.keys.first())
        }
    }

    fun take(timestamp: Long): Frame? = synchronized(frames) { frames.remove(timestamp) }
}

/** Owns one user-initiated sweep. Image sampling and decisions run on the analyzer worker. */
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
    private val pending = ArrayDeque<Sample>()
    val scanning: Boolean get() = step != null
    var exposureRevision = 0L
        private set

    fun toggle() {
        if (!cameraActive() || scanning) return
        if (held != null) {
            restoreAutomatic(AntiFlickerState.READY)
            return
        }
        window = null
        postStatus(AntiFlickerStatus(AntiFlickerState.SCANNING))
        measure(null) { baseline ->
            if (baseline == null || !baseline.reading.hasBands) {
                restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
            } else {
                val candidates = ArrayDeque(FlickerMeter.candidates(baseline.actual, exposureRange, isoRange))
                tryNext(baseline, candidates, null)
            }
        }
    }

    fun inspect(image: ImageProxy, crop: Rect, selection: CurtainFrameSelection) {
        val measuring = step
        val locked = held
        if (measuring == null && locked == null) return
        val bounds = FrameRegion(crop.left, crop.top, crop.right, crop.bottom)
        val currentWindow = window ?: (selection.sensorRegion ?: CurtainRegion.Default)
            .inscribedLumaRegion(bounds)
            ?.let { Window(bounds, it, selection.revision).also { selected -> window = selected } } ?: return
        if (currentWindow.crop != bounds || currentWindow.revision != selection.revision) {
            restoreAutomatic(AntiFlickerState.READY)
            return
        }
        val timestamp = image.imageInfo.timestamp
        if (measuring == null && timestamp - lastCheckNs < 300_000_000L) return
        val planes = image.planes
        if (planes.size < 3) return
        val (y, u, v) = planes.map { FlickerPlane(it.buffer, it.rowStride, it.pixelStride) }
        val reading = FlickerMeter.read(y, u, v, currentWindow.region)
        if (measuring == null) {
            lastCheckNs = timestamp
            val previous = locked ?: return
            changedReadings = if (reading?.consistentWith(previous) == true) 0 else changedReadings + 1
            if (changedReadings >= 3) restoreAutomatic(AntiFlickerState.READY)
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
                postStatus(AntiFlickerStatus(AntiFlickerState.LOCKED, verified.actual.timeNs))
            } else restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
        }
    }

    private fun measure(exposure: FlickerExposure?, complete: (Measurement?) -> Unit) {
        val measuring = Step(exposure, complete)
        step = measuring
        pending.clear()
        timeout = worker.schedule({ finish(measuring, null) }, 650, TimeUnit.MILLISECONDS)
        main.execute {
            if (cameraActive() && step === measuring) {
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
        if (cameraActive()) measuring.complete(measurement)
    }

    private fun restoreAutomatic(state: AntiFlickerState) {
        held = null
        window = null
        step = null
        pending.clear()
        timeout?.cancel(false)
        exposureRevision++
        main.execute {
            if (cameraActive()) {
                clearCaptureOptions()
                report(AntiFlickerStatus(state))
            }
        }
    }

    /** When stopping the session, also detach the metadata callback from the camera control. */
    fun clearCaptureOptions(detach: Boolean = false) {
        control.applyCamera2InteropAsync {
            clearCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE)
            clearCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME)
            clearCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY)
            clearCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION)
            if (detach) repeatingCaptureCallback = null
        }
    }

    private fun postStatus(status: AntiFlickerStatus) = main.execute {
        if (cameraActive()) report(status)
    }
}
