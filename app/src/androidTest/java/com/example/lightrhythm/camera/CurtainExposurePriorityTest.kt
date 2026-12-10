package com.example.lightrhythm.camera

import android.graphics.Rect
import androidx.camera.core.CameraControl
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.concurrent.futures.CallbackToFutureAdapter
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class CurtainExposurePriorityTest {
    @Test fun shutterStopsTheSweepAndWaitsForAutomaticExposure() = checkCamera { camera ->
        camera.startManualTrial()
        val requests = CopyOnWriteArrayList<(() -> Unit)?>()
        camera.meter.reserveCapture { requests.add(it) }
        camera.flushWorker()
        assertEquals(2, camera.exposureChanges.size)
        assertTrue(requests.isEmpty())

        camera.meter.reserveCapture { assertNull(it) }
        camera.exposureChanges[1].set(null)
        assertEquals(1, requests.size)
        assertEquals(AntiFlickerState.INTERRUPTED, camera.statuses.last())
        assertFalse(camera.meter.changingExposure)

        camera.meter.reserveCapture { assertNull(it) }
        requireNotNull(requests.single()).invoke()
        camera.meter.reserveCapture { requireNotNull(it).invoke() }
        assertEquals(2, camera.exposureChanges.size)
    }

    @Test fun failedExposureResetDoesNotAdmitACapture() = checkCamera { camera ->
        camera.startManualTrial()
        val requests = CopyOnWriteArrayList<(() -> Unit)?>()
        camera.meter.reserveCapture { requests.add(it) }
        camera.flushWorker()
        camera.exposureChanges[1].setException(IllegalStateException("Camera stopped"))
        assertEquals(1, requests.size)
        assertNull(requests.single())
        assertFalse(camera.statuses.contains(AntiFlickerState.INTERRUPTED))
        assertEquals(2, camera.exposureChanges.size)
    }

    @Test fun exposureAcknowledgedAfterTheDeadlineDoesNotTakeALatePhoto() = checkCamera { camera ->
        camera.startManualTrial()
        val requests = CopyOnWriteArrayList<(() -> Unit)?>()
        val returned = CountDownLatch(1)
        camera.meter.reserveCapture {
            requests.add(it)
            returned.countDown()
        }
        camera.flushWorker()
        assertTrue(returned.await(2, TimeUnit.SECONDS))
        camera.exposureChanges[1].set(null)
        assertEquals(1, requests.size)
        assertNull(requests.single())
    }

    private fun checkCamera(test: (TestCamera) -> Unit) {
        val camera = TestCamera()
        try {
            test(camera)
        } finally {
            camera.worker.shutdownNow()
        }
    }

    private class TestCamera {
        val worker = Executors.newSingleThreadScheduledExecutor()
        val statuses = CopyOnWriteArrayList<AntiFlickerState>()
        val exposureChanges = CopyOnWriteArrayList<CallbackToFutureAdapter.Completer<Void>>()
        private val results = FlickerCaptureResults()
        private val control = testProxy<CameraControl> { method ->
            check(method == "applyInteropAsync")
            CallbackToFutureAdapter.getFuture<Void> {
                exposureChanges.add(it)
                "camera exposure update"
            }
        }
        val meter = CurtainAntiFlicker(control, 2_000_000L..20_000_000L, 80..800, results,
            worker, Executor { it.run() }, cameraActive = { true }, report = { statuses.add(it.state) })

        fun startManualTrial() {
            worker.submit {
                repeat(3) { read(1_000_000_000L + it * 200_000_000L) }
                assertEquals(AntiFlickerState.SCANNING, statuses.last())
                assertTrue(exposureChanges.isEmpty())
                repeat(5) { read(1_440_000_000L + it * 34_000_000L) }
                assertEquals(1, exposureChanges.size)
                exposureChanges[0].set(null)
            }.get(2, TimeUnit.SECONDS)
        }

        fun flushWorker() {
            worker.submit {}.get(2, TimeUnit.SECONDS)
        }

        private fun read(timestamp: Long) {
            val width = 224
            val height = 212
            val bounds = Rect(0, 0, width, height)
            val info = testProxy<ImageInfo> { method ->
                check(method == "getTimestamp")
                timestamp
            }
            val planes = arrayOf(
                plane(width, height) { y -> (150 + 32 * sin(2 * PI * y / 26)).roundToInt() },
                plane(width / 2, height / 2) { 128 },
                plane(width / 2, height / 2) { 128 },
            )
            val image = testProxy<ImageProxy> { method ->
                when (method) {
                    "getPlanes" -> planes
                    "getImageInfo" -> info
                    else -> error("Unexpected image method: $method")
                }
            }
            results.record(timestamp, FlickerCaptureResults.Frame(FlickerExposure(5_500_000L, 200, 33_333_333L), true))
            meter.inspect(image, bounds, CurtainFrameSelection(0, 1, null), editing = false)
        }

        private fun plane(width: Int, height: Int, intensity: (Int) -> Int): ImageProxy.PlaneProxy {
            val data = ByteBuffer.allocate(width * height)
            for (row in 0 until height) {
                val value = intensity(row).toByte()
                repeat(width) { column -> data.put(row * width + column, value) }
            }
            return testProxy { method ->
                when (method) {
                    "getBuffer" -> data
                    "getRowStride" -> width
                    "getPixelStride" -> 1
                    else -> error("Unexpected plane method: $method")
                }
            }
        }
    }
}

private inline fun <reified T : Any> testProxy(crossinline result: (String) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
        result(method.name)
    } as T
