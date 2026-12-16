package com.example.lightrhythm.camera

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt.EGL_OPENGL_ES3_BIT_KHR
import android.opengl.GLES30.*
import android.os.SystemClock
import com.example.lightrhythm.restoration.BandDecision
import com.example.lightrhythm.restoration.PreviewRestoration
import com.example.lightrhythm.restoration.RestorationMode
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BandModelGpuTest {
    @Test fun redrawSwitchesGainAndNextFrameWithoutDecisionUsesBaseline() = withPbuffer {
        val latest = AtomicReference<CurtainDisplayFrame?>()
        val revision = AtomicLong(1L)
        var selected = false
        val renderer = PreviewRenderer(latest, revision, { true }, { selected }) {
            error("Preview shader compilation or linking failed")
        }
        renderer.onSurfaceCreated(null, null)
        renderer.onSurfaceChanged(null, SIZE, SIZE)
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(192, 192, 192))
            val geometry = FrameGeometry(SIZE, SIZE, 0)
            val pixel = ByteBuffer.allocateDirect(4)
            fun maps(decision: BandDecision?, vivid: Boolean = false) = PreviewRestoration(
                1, 1, floatArrayOf(32f, -16f, 1f, 4f), null, 100f, false,
                listOf(RestorationMode.COLOR_BANDS), hasRegion = false, bandDecision = decision, vivid = vivid,
            )
            fun draw(id: Long, maps: PreviewRestoration, model: Boolean): List<Int> {
                selected = model
                // Refresh only the delivery time to isolate gain binding from the 150 ms
                // expiry gate, including on emulators with a slow first shader draw.
                val frame = CameraFrame(id, 1L, id, SystemClock.elapsedRealtimeNanos(), bitmap, geometry)
                latest.set(CurtainDisplayFrame(frame, revision.get(), CurtainRegion.Default,
                    correction = null, restored = RestoredPreview(id, maps)))
                renderer.onDrawFrame(null)
                pixel.clear()
                glReadPixels(SIZE / 2, SIZE / 2, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel)
                assertEquals("GL error on frame $id, model=$model", GL_NO_ERROR, glGetError())
                return List(3) { pixel.get(it).toInt() and 255 }
            }

            // At full weight, the map adds 32 blue, -16 red and 4 luma units.
            val withModel = maps(BandDecision(probability = .15f, gain = .25f, columns = false))
            val baseline = draw(1L, withModel, model = false)
            checkRgb(baseline, 180, 198, 228)
            val reduced = draw(1L, withModel, model = true)
            checkRgb(reduced, 189, 193, 201)
            assertEquals("A after B", baseline, draw(1L, withModel, model = false))
            // Leave the non-unit gain bound before switching frames, with the model still on.
            assertEquals("B after A", reduced, draw(1L, withModel, model = true))
            assertEquals("No stale gain", baseline, draw(2L, maps(null), model = true))
            val fallback = maps(BandDecision(.99f, 1f, false), vivid = true)
            checkRgb(draw(3L, fallback, model = false), 192, 192, 192)
            assertEquals(baseline, draw(3L, fallback, model = true))
            checkRgb(draw(3L, fallback, model = false), 192, 192, 192)
        } finally {
            latest.set(null)
            bitmap.recycle()
        }
    }

    private fun checkRgb(rgb: List<Int>, r: Int, g: Int, b: Int) {
        val expected = listOf(r, g, b)
        assertTrue("Expected $expected ±1, got $rgb", rgb.indices.all { abs(rgb[it] - expected[it]) <= 1 })
    }

    private fun withPbuffer(test: () -> Unit) {
        val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(display != EGL_NO_DISPLAY)
        val version = IntArray(2)
        check(eglInitialize(display, version, 0, version, 1))
        var context = EGL_NO_CONTEXT
        var surface = EGL_NO_SURFACE
        try {
            val attributes = intArrayOf(
                EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "No GLES 3 RGBA8 pbuffer configuration"
            }
            val config = checkNotNull(configs[0])
            context = eglCreateContext(display, config, EGL_NO_CONTEXT,
                intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
            check(context != EGL_NO_CONTEXT)
            surface = eglCreatePbufferSurface(display, config,
                intArrayOf(EGL_WIDTH, SIZE, EGL_HEIGHT, SIZE, EGL_NONE), 0)
            check(surface != EGL_NO_SURFACE)
            check(eglMakeCurrent(display, surface, surface, context))
            test()
        } finally {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface)
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
            eglTerminate(display)
            eglReleaseThread()
        }
    }

    private companion object { const val SIZE = 32 }
}
