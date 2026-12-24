package com.example.lightrhythm.camera

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.util.Log
import com.example.lightrhythm.BuildConfig
import com.example.lightrhythm.restoration.PreviewRestoration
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
    @Volatile var showsCorrection = true
        private set
    // Contest frames already carry the selected algorithm. Only the lab overrides gain on redraw.
    @Volatile private var bandModelSelected = HAS_BAND_COMPARISON

    init {
        setEGLContextClientVersion(3)
        setRenderer(PreviewRenderer(latest, revision, { showsCorrection }, { bandModelSelected }, onError))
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
        showsCorrection = value
        requestRender()
    }

    fun showBandModel(value: Boolean) {
        if (!BuildConfig.BAND_MODEL_LAB || bandModelSelected == value) return
        bandModelSelected = value
        requestRender()
    }
}

internal const val PREVIEW_BUDGET_NANOS = 150_000_000L

internal data class RestoredPreview(
    val frameId: Long, val maps: PreviewRestoration, val modelGain: Float = maps.bandDecision?.gain ?: 1f,
)

internal data class CurtainDisplayFrame(
    val frame: CameraFrame,
    val revision: Long,
    val region: CurtainRegion,
    val correction: CurtainCorrection?,
    val restored: RestoredPreview? = null,
) {
    fun usableRestoration(currentRevision: Long, now: Long): PreviewRestoration? = restored?.takeIf {
        it.frameId == frame.id && revision == currentRevision &&
            now - frame.receivedNanos in 0..PREVIEW_BUDGET_NANOS
    }?.maps
    fun usableCorrection(currentRevision: Long, now: Long): CurtainCorrection? =
        correction?.takeIf { matches(currentRevision, now, it) }

    private fun matches(currentRevision: Long, now: Long, value: CurtainCorrection): Boolean =
        revision == currentRevision && now - frame.receivedNanos in 0..PREVIEW_BUDGET_NANOS &&
            value.matches(frame.id, frame.geometry.height)
}

internal class PreviewRenderer(
    private val latest: AtomicReference<CurtainDisplayFrame?>,
    private val revision: AtomicLong,
    private val corrected: () -> Boolean,
    private val bandModelSelected: () -> Boolean,
    private val onError: () -> Unit,
) : GLSurfaceView.Renderer {
    private val vertices = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val texture = IntArray(4)
    private val uniforms = HashMap<String, Int>()
    private val vertexBuffer = IntArray(1)
    private val gainBuffer = ByteBuffer.allocateDirect(1920 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val mapBuffer = ByteBuffer.allocateDirect(
        PreviewRestoration.ANALYSIS_LIMIT * PreviewRestoration.ANALYSIS_LIMIT * 4 * Float.SIZE_BYTES,
    ).order(ByteOrder.nativeOrder()).asFloatBuffer()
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
    private var uploadedMapsId = -1L
    private val mapWidths = IntArray(4)
    private val mapHeights = IntArray(4)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        uploadedId = -1
        uploadedGainId = -1
        uploadedMapsId = -1
        mapWidths.fill(0)
        mapHeights.fill(0)
        textureWidth = 0
        uniforms.clear()
        textureHeight = 0
        program = compileProgram()
        if (program == 0) {
            onError()
            return
        }
        glGenBuffers(1, vertexBuffer, 0)
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer[0])
        glBufferData(GL_ARRAY_BUFFER, 8 * Float.SIZE_BYTES, vertices, GL_STATIC_DRAW)
        glGenTextures(texture.size, texture, 0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GL_TEXTURE_2D, texture[1])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        for (index in 2..3) {
            glBindTexture(GL_TEXTURE_2D, texture[index])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        }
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
        val assisted = bandModelSelected()
        val restored = if (showRestored) displayFrame.usableRestoration(revision.get(), now)
            ?.takeUnless { it.vivid && !assisted } else null
        val picture = frame.bitmap
        val geometry = frame.geometry
        val area = FitArea.of(surfaceWidth, surfaceHeight, geometry)
        glViewport(area.left.roundToInt(), (surfaceHeight - area.top - area.height).roundToInt(),
            area.width.roundToInt(), area.height.roundToInt())
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        if (newFrame) {
            if (textureWidth != geometry.width || textureHeight != geometry.height) {
                GLUtils.texImage2D(GL_TEXTURE_2D, 0, picture, 0)
                textureWidth = geometry.width
                textureHeight = geometry.height
            } else GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, picture)
            uploadedId = frame.id
        }
        val correction = if (showRestored && restored == null) displayFrame.usableCorrection(revision.get(), now) else null
        glUniform1f(uniform("strength"), correction?.strength ?: 0f)
        glUniform1i(uniform("picture"), 0)
        glUniform1i(uniform("gainMap"), 1)
        glUniform1i(uniform("repairMode"), if (restored == null) 0 else if (restored.moire) 2 else 1)
        if (correction != null) bindCorrection(frame, correction)
        if (restored != null) bindRestoration(frame.id, restored, if (assisted) displayFrame.restored?.modelGain ?: 1f else 1f)
        if (correction != null || restored?.hasRegion == true) bindRegion(displayFrame.region)
        glUniform1i(uniform("rotation"), geometry.rotation / 90)
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer[0])
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisableVertexAttribArray(0)
        if (newFrame) recordPresentation(SystemClock.elapsedRealtimeNanos(), frame.receivedNanos,
            restored != null || correction != null)
    }

    private fun bindCorrection(frame: CameraFrame, correction: CurtainCorrection) {
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, texture[1])
        if (uploadedGainId != frame.id) {
            gainBuffer.clear()
            gainBuffer.put(correction.rgbGains).flip()
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB32F, frame.geometry.height, 1, 0, GL_RGB, GL_FLOAT, gainBuffer)
            uploadedGainId = frame.id
        }
        glUniform1f(uniform("rows"), frame.geometry.height.toFloat())
    }

    private fun bindRestoration(frameId: Long, maps: PreviewRestoration, modelGain: Float) {
        glUniform1i(uniform("colorMap"), 2)
        glUniform1i(uniform("detailMap"), 3)
        glUniform1f(uniform("threshold"), maps.threshold)
        glUniform1i(uniform("hasRegion"), if (maps.hasRegion) 1 else 0)
        glUniform1i(uniform("hasDetail"), if (maps.detailMap != null) 1 else 0)
        // A/B shares the same maps and exposure. Rebind the gain even on a redraw of this frame.
        glUniform1i(uniform("vivid"), if (maps.vivid) 1 else 0)
        val scale = if (maps.bandDecision != null) modelGain else 1f
        glUniform1f(uniform("bandScale"), scale)
        if (uploadedMapsId == frameId) return
        uploadMap(2, maps.colorMap, maps.width, maps.height)
        maps.detailMap?.let { uploadMap(3, it, maps.width, maps.height) }
        uploadedMapsId = frameId
    }

    private fun uploadMap(unit: Int, data: FloatArray, width: Int, height: Int) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, texture[unit])
        mapBuffer.clear()
        mapBuffer.put(data).flip()
        if (mapWidths[unit] != width || mapHeights[unit] != height) {
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, width, height, 0, GL_RGBA, GL_FLOAT, mapBuffer)
            mapWidths[unit] = width
            mapHeights[unit] = height
        } else {
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, GL_RGBA, GL_FLOAT, mapBuffer)
        }
    }

    private fun uniform(name: String): Int = uniforms.getOrPut(name) { glGetUniformLocation(program, name) }

    private fun bindRegion(region: CurtainRegion) {
        region.corners.forEachIndexed { i, point ->
            corners[i * 2] = point.x
            corners[i * 2 + 1] = point.y
        }
        glUniform2fv(uniform("corners"), 4, corners, 0)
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
            uniform highp sampler2D colorMap;
            uniform highp sampler2D detailMap;
            uniform int repairMode;
            uniform bool hasRegion;
            uniform bool hasDetail;
            uniform float threshold;
            uniform float bandScale;
            uniform bool vivid;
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
            float ramp(float v, float low, float high) {
                return clamp((v - low) / (high - low), 0.0, 1.0);
            }
            // Same Rec.601 luma/chroma math and gamut constraints as the still renderer.
            vec3 restorePixel(vec3 original, vec2 p) {
                float region = hasRegion ? screenWeight(p) : 1.0;
                if (region < 0.001) return original;
                vec3 rgb = original * 255.0;
                float y = dot(rgb, vec3(0.299, 0.587, 0.114));
                float saturation = max(rgb.r, max(rgb.g, rgb.b)) - min(rgb.r, min(rgb.g, rgb.b));
                vec4 profile = texture(colorMap, p);
                vec4 detail = hasDetail ? texture(detailMap, p) : vec4(1.0, 0.0, 0.0, 0.0);
                vec2 chroma = rgb.br - y;
                vec2 delta = profile.xy;
                float changeY = y * (detail.x - 1.0) * region;
                float weight;
                if (repairMode == 2) {
                    weight = profile.z * ramp(y, threshold - 60.0, threshold - 19.0)
                        * (1.0 - ramp(saturation, 78.0, 140.0));
                    if (weight > 0.001) {
                        delta = clamp(profile.xy - chroma, -64.0, 64.0) * detail.z;
                        float wave = y - profile.w;
                        float edge = 1.0 - ramp(abs(wave), 7.0, 22.0);
                        float fine = clamp(wave, -7.0, 7.0) * 0.75 * detail.w;
                        changeY += (detail.y - fine) * detail.z * edge * weight;
                    } else {
                        delta = vec2(0.0);
                    }
                } else {
                    float fade = vivid ? ramp(saturation, 150.0, 230.0) : ramp(saturation, 72.0, 134.0);
                    weight = profile.z * ramp(y, threshold - 48.0, threshold - 12.0) * (1.0 - fade);
                    delta *= bandScale;
                    changeY += profile.w * weight * min(1.0, bandScale);
                }
                delta *= weight;
                if (max(abs(changeY), max(abs(delta.x), abs(delta.y))) < 0.45) return original;
                y = clamp(y + changeY, 0.0, 255.0);
                chroma += delta;
                float g = -(0.299 * chroma.y + 0.114 * chroma.x) / 0.587;
                float low = min(g, min(chroma.x, chroma.y));
                float high = max(g, max(chroma.x, chroma.y));
                float gamut = min(1.0, min(low < 0.0 ? -y / low : 1.0,
                    high > 0.0 ? (255.0 - y) / high : 1.0));
                return (vec3(y) + vec3(chroma.y, g, chroma.x) * gamut) / 255.0;
            }
            void main() {
                vec2 p = uv;
                if (rotation == 1) p = vec2(uv.y, 1.0 - uv.x);
                if (rotation == 2) p = vec2(1.0 - uv.x, 1.0 - uv.y);
                if (rotation == 3) p = vec2(1.0 - uv.y, uv.x);
                vec4 original = texture(picture, p);
                color = original;
                if (repairMode > 0) {
                    color = vec4(restorePixel(original.rgb, p), original.a);
                } else if (strength > 0.0) {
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
