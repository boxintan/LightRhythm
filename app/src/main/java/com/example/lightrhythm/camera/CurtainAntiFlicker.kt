package com.example.lightrhythm.camera

import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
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
    private var window: FrameRegion? = null
    private var held = false
    private val pending = ArrayDeque<Sample>()
    val scanning: Boolean get() = step != null

    fun toggle() {
        if (!cameraActive() || scanning) return
        if (held) {
            restoreAutomatic(AntiFlickerState.READY)
            return
        }
        window = null
        postStatus(AntiFlickerStatus(AntiFlickerState.SCANNING))
        measure(null) { baseline ->
            if (baseline == null || baseline.reading.bands < .023) {
                restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
            } else {
                val candidates = ArrayDeque(FlickerMeter.candidates(baseline.actual, exposureRange, isoRange))
                tryNext(baseline, candidates, null)
            }
        }
    }

    fun inspect(image: ImageProxy, crop: Rect, region: CurtainRegion?) {
        val measuring = step ?: return
        val readingRegion = window ?: (region ?: CurtainRegion.Default)
            .inscribedLumaRegion(FrameRegion(crop.left, crop.top, crop.right, crop.bottom))
            ?.also { window = it } ?: return
        val plane = image.planes[0]
        FlickerMeter.read(plane.buffer, plane.rowStride, plane.pixelStride, readingRegion)?.let {
            pending.addLast(Sample(image.imageInfo.timestamp, it))
            if (pending.size > 6) pending.removeFirst()
        }
        val samples = pending.iterator()
        while (samples.hasNext() && step === measuring) {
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
                val values = measuring.measurements
                val reading = FlickerReading(
                    values.map { it.reading.bands }.sorted()[1],
                    values.map { it.reading.brightness }.sorted()[1],
                    values.map { it.reading.highlights }.sorted()[1],
                )
                finish(measuring, Measurement(values.last().actual, reading))
            }
        }
    }

    private fun tryNext(baseline: Measurement, candidates: ArrayDeque<FlickerExposure>, best: Measurement?) {
        val candidate = candidates.pollFirst()
        if (candidate != null) {
            measure(candidate) { measured ->
                val winner = if (measured != null && measured.reading.improves(baseline.reading) &&
                    (best == null || measured.reading.bands < best.reading.bands)) measured else best
                tryNext(baseline, candidates, winner)
            }
        } else if (best != null) {
            // Check the original automatic exposure again to reject changes in the scene during the sweep.
            measure(null) { repeated ->
                if (repeated != null && repeated.reading.consistentWith(baseline.reading)) {
                    verify(best.actual, repeated.reading)
                } else restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
            }
        } else restoreAutomatic(AntiFlickerState.NO_IMPROVEMENT)
    }

    private fun verify(exposure: FlickerExposure, baseline: FlickerReading) {
        measure(exposure) { verified ->
            if (verified != null && verified.reading.improves(baseline)) {
                held = true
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
        held = false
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
