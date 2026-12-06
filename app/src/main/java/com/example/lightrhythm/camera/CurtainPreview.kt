package com.example.lightrhythm.camera

import android.graphics.Bitmap

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

internal class CurtainPreview(context: Context, onError: () -> Unit) : GLSurfaceView(context) {
    private val latest = AtomicReference<CurtainDisplayFrame?>()
    private val revision = AtomicLong()
    @Volatile private var corrected = true

    init {
        setEGLContextClientVersion(3)
        setRenderer(PreviewRenderer(latest, revision, { corrected }, onError))
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun show(frame: CurtainDisplayFrame?) {
        latest.set(frame)
        requestRender()
    }

    fun setCorrectionRevision(value: Long) {
        revision.set(value)
        requestRender()
    }

    fun showCorrection(value: Boolean) {
        corrected = value
        requestRender()
    }
}

internal const val PREVIEW_BUDGET_NANOS = 150_000_000L

internal data class RestoredPreview(val frameId: Long, val bitmap: Bitmap)

internal data class CurtainDisplayFrame(
    val frame: CameraFrame,
    val revision: Long,
    val region: CurtainRegion,
    val correction: CurtainCorrection?,
    val restored: RestoredPreview? = null,
) {
    fun usableRestoration(currentRevision: Long, now: Long): Bitmap? = restored?.takeIf {
        it.frameId == frame.id && revision == currentRevision &&
            now - frame.receivedNanos in 0..PREVIEW_BUDGET_NANOS &&
            it.bitmap.width == frame.geometry.width && it.bitmap.height == frame.geometry.height
    }?.bitmap
    fun usableCorrection(currentRevision: Long, now: Long): CurtainCorrection? =
        correction?.takeIf { matches(currentRevision, now, it) }

    private fun matches(currentRevision: Long, now: Long, value: CurtainCorrection): Boolean =
        revision == currentRevision && now - frame.receivedNanos in 0..PREVIEW_BUDGET_NANOS &&
            value.matches(frame.id, frame.geometry.height)
}

private class PreviewRenderer(
    private val latest: AtomicReference<CurtainDisplayFrame?>,
    private val revision: AtomicLong,
    private val corrected: () -> Boolean,
    private val onError: () -> Unit,
) : GLSurfaceView.Renderer {
    private val vertices = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val texture = IntArray(2)
    private val vertexBuffer = IntArray(1)
    private val gainBuffer = ByteBuffer.allocateDirect(1920 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val corners = FloatArray(8)
    private val latency = LongArray(60)
    private var firstPresentedNanos = 0L
    private var sampleCount = 0
    private var correctedSamples = 0
    private var program = 0
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var textureWidth = 0
    private var textureHeight = 0
    private var uploadedId = -1L
    private var uploadedGainId = -1L
    private var uploadedRestored = false

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        uploadedId = -1
        uploadedGainId = -1
        textureWidth = 0
        textureHeight = 0
        program = compileProgram()
        if (program == 0) {
            onError()
            return
        }
        glGenBuffers(1, vertexBuffer, 0)
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer[0])
        glBufferData(GL_ARRAY_BUFFER, 8 * Float.SIZE_BYTES, vertices, GL_STATIC_DRAW)
        glGenTextures(2, texture, 0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GL_TEXTURE_2D, texture[1])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
    }

    override fun onDrawFrame(gl: GL10?) {
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        if (program == 0) return
        val displayFrame = latest.get() ?: return
        val frame = displayFrame.frame
        val newFrame = uploadedId != frame.id
        val now = SystemClock.elapsedRealtimeNanos()
        val showRestored = corrected()
        val restored = if (showRestored) displayFrame.usableRestoration(revision.get(), now) else null
        val picture = restored ?: frame.bitmap
        val geometry = frame.geometry
        val area = FitArea.of(surfaceWidth, surfaceHeight, geometry)
        glViewport(area.left.roundToInt(), (surfaceHeight - area.top - area.height).roundToInt(),
            area.width.roundToInt(), area.height.roundToInt())
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        if (newFrame || uploadedRestored != (restored != null)) {
            if (textureWidth != geometry.width || textureHeight != geometry.height) {
                GLUtils.texImage2D(GL_TEXTURE_2D, 0, picture, 0)
                textureWidth = geometry.width
                textureHeight = geometry.height
            } else GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, picture)
            uploadedId = frame.id
            uploadedRestored = restored != null
        }
        val correction = if (showRestored && restored == null) displayFrame.usableCorrection(revision.get(), now) else null
        glUniform1f(glGetUniformLocation(program, "strength"), correction?.strength ?: 0f)
        glUniform1i(glGetUniformLocation(program, "picture"), 0)
        glUniform1i(glGetUniformLocation(program, "gainMap"), 1)
        if (correction != null) bindCorrection(frame, displayFrame.region, correction)
        glUniform1i(glGetUniformLocation(program, "rotation"), geometry.rotation / 90)
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer[0])
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisableVertexAttribArray(0)
        if (newFrame) recordPresentation(SystemClock.elapsedRealtimeNanos(), frame.receivedNanos,
            restored != null || correction != null)
    }

    private fun bindCorrection(frame: CameraFrame, region: CurtainRegion, correction: CurtainCorrection) {
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, texture[1])
        if (uploadedGainId != frame.id) {
            gainBuffer.clear()
            gainBuffer.put(correction.rgbGains).flip()
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB32F, frame.geometry.height, 1, 0, GL_RGB, GL_FLOAT, gainBuffer)
            uploadedGainId = frame.id
        }
        region.corners.forEachIndexed { i, point ->
            corners[i * 2] = point.x
            corners[i * 2 + 1] = point.y
        }
        glUniform2fv(glGetUniformLocation(program, "corners"), 4, corners, 0)
        glUniform1f(glGetUniformLocation(program, "rows"), frame.geometry.height.toFloat())
    }

    private fun recordPresentation(now: Long, received: Long, applied: Boolean) {
        if (sampleCount == 0) firstPresentedNanos = now
        latency[sampleCount++] = (now - received) / 1_000_000
        if (applied) correctedSamples++
        if (sampleCount < latency.size) return
        latency.sort()
        val fps = ((sampleCount - 1) * 1e9 / (now - firstPresentedNanos).coerceAtLeast(1)).roundToInt()
        Log.i("CurtainPreview", "fps=" + fps + " frameToDrawP95Ms=" + latency[56] +
            " correctedFrames=" + correctedSamples + "/" + sampleCount)
        sampleCount = 0
        correctedSamples = 0
    }

    private fun compileProgram(): Int {
        val vertex = compileShader(GL_VERTEX_SHADER, VERTEX)
        val fragment = compileShader(GL_FRAGMENT_SHADER, FRAGMENT)
        val shaderProgram = glCreateProgram()
        if (vertex != 0) glAttachShader(shaderProgram, vertex)
        if (fragment != 0) glAttachShader(shaderProgram, fragment)
        glLinkProgram(shaderProgram)
        val linked = IntArray(1)
        glGetProgramiv(shaderProgram, GL_LINK_STATUS, linked, 0)
        if (vertex != 0) glDeleteShader(vertex)
        if (fragment != 0) glDeleteShader(fragment)
        if (linked[0] != GL_TRUE) {
            android.util.Log.e("CurtainPreview", glGetProgramInfoLog(shaderProgram))
            glDeleteProgram(shaderProgram)
            return 0
        }
        return shaderProgram
    }

    private fun compileShader(kind: Int, source: String): Int {
        val shader = glCreateShader(kind)
        glShaderSource(shader, source)
        glCompileShader(shader)
        val compiled = IntArray(1)
        glGetShaderiv(shader, GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == GL_TRUE) return shader
        android.util.Log.e("CurtainPreview", glGetShaderInfoLog(shader))
        glDeleteShader(shader)
        return 0
    }

    companion object {
        private const val VERTEX = """#version 300 es
            layout(location = 0) in vec2 position;
            out vec2 uv;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                uv = vec2(position.x * 0.5 + 0.5, 0.5 - position.y * 0.5);
            }
        """

        private const val FRAGMENT = """#version 300 es
            precision highp float;
            in vec2 uv;
            out vec4 color;
            uniform sampler2D picture;
            uniform sampler2D gainMap;
            uniform int rotation;
            uniform vec2 corners[4];
            uniform float rows;
            uniform float strength;
            vec3 linearize(vec3 v) {
                return mix(v / 12.92, pow((v + 0.055) / 1.055, vec3(2.4)), greaterThan(v, vec3(0.04045)));
            }
            vec3 encode(vec3 v) {
                v = clamp(v, 0.0, 1.0);
                return mix(12.92 * v, 1.055 * pow(v, vec3(1.0 / 2.4)) - 0.055, greaterThan(v, vec3(0.0031308)));
            }
            float screenWeight(vec2 p) {
                float distance = 1.0;
                for (int i = 0; i < 4; i++) {
                    vec2 a = corners[i];
                    vec2 edge = corners[(i + 1) % 4] - a;
                    vec2 delta = p - a;
                    distance = min(distance, (edge.x * delta.y - edge.y * delta.x) / length(edge));
                }
                return smoothstep(0.0, 0.012, distance);
            }
            void main() {
                vec2 p = uv;
                if (rotation == 1) p = vec2(uv.y, 1.0 - uv.x);
                if (rotation == 2) p = vec2(1.0 - uv.x, 1.0 - uv.y);
                if (rotation == 3) p = vec2(1.0 - uv.y, uv.x);
                vec4 original = texture(picture, p);
                color = original;
                if (strength > 0.0) {
                    float amount = screenWeight(p) * strength;
                    if (amount > 0.0) {
                        int row = int(clamp(floor(p.y * rows), 0.0, rows - 1.0));
                        vec3 linear = linearize(original.rgb);
                        vec3 fixedColor = linear * texelFetch(gainMap, ivec2(row, 0), 0).rgb;
                        vec3 yWeights = vec3(0.2126, 0.7152, 0.0722);
                        fixedColor *= dot(linear, yWeights) / max(0.000001, dot(fixedColor, yWeights));
                        color = vec4(encode(mix(linear, fixedColor, amount)), original.a);
                    }
                }
            }
        """
    }
}
