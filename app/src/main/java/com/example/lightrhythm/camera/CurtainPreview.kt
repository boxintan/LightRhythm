package com.example.lightrhythm.camera

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

internal class CurtainPreview(context: Context, onError: () -> Unit) : GLSurfaceView(context) {
    private val latest = AtomicReference<CameraFrame?>()

    init {
        setEGLContextClientVersion(3)
        setRenderer(PreviewRenderer(latest, onError))
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun show(frame: CameraFrame?) {
        latest.set(frame)
        requestRender()
    }
}

private class PreviewRenderer(
    private val latest: AtomicReference<CameraFrame?>,
    private val onError: () -> Unit,
) : GLSurfaceView.Renderer {
    private val vertices = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val texture = IntArray(1)
    private var program = 0
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var textureWidth = 0
    private var textureHeight = 0
    private var uploadedId = -1L

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        uploadedId = -1
        textureWidth = 0
        textureHeight = 0
        program = compileProgram()
        if (program == 0) {
            onError()
            return
        }
        glGenTextures(1, texture, 0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
    }

    override fun onDrawFrame(gl: GL10?) {
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        if (program == 0) return
        val frame = latest.get() ?: return
        val geometry = frame.geometry
        val area = FitArea.of(surfaceWidth, surfaceHeight, geometry)
        glViewport(area.left.roundToInt(), (surfaceHeight - area.top - area.height).roundToInt(),
            area.width.roundToInt(), area.height.roundToInt())
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        if (uploadedId != frame.id) {
            if (textureWidth != geometry.width || textureHeight != geometry.height) {
                GLUtils.texImage2D(GL_TEXTURE_2D, 0, frame.bitmap, 0)
                textureWidth = geometry.width
                textureHeight = geometry.height
            } else GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, frame.bitmap)
            uploadedId = frame.id
        }
        glUniform1i(glGetUniformLocation(program, "picture"), 0)
        glUniform1i(glGetUniformLocation(program, "rotation"), geometry.rotation / 90)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, vertices)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisableVertexAttribArray(0)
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
            uniform int rotation;
            void main() {
                vec2 p = uv;
                if (rotation == 1) p = vec2(uv.y, 1.0 - uv.x);
                if (rotation == 2) p = vec2(1.0 - uv.x, 1.0 - uv.y);
                if (rotation == 3) p = vec2(1.0 - uv.y, uv.x);
                color = texture(picture, p);
            }
        """
    }
}
