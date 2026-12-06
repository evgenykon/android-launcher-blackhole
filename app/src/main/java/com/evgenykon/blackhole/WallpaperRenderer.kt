package com.evgenykon.blackhole

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Оффскрин-рендер того же шейдера чёрной дыры в Bitmap — для установки в качестве обоев.
 * Отдельный EGL-контекст с pbuffer'ом, полное разрешение экрана, один кадр.
 */
object WallpaperRenderer {

    private const val TAG = "WallpaperRenderer"

    /**
     * @param dim затемнение 0..1 (обои должны быть темнее, чтобы значки читались)
     * @return ARGB-битмап или null при ошибке
     */
    fun render(
        width: Int,
        height: Int,
        time: Float,
        tiltX: Float,
        tiltY: Float,
        flash: Float,
        dim: Float
    ): Bitmap? {
        var display: EGLDisplay? = null
        var surface: EGLSurface? = null
        var context: EGLContext? = null
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return null
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val configCount = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, configCount, 0) || configCount[0] == 0) {
                return null
            }
            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) return null

            val surfaceAttribs = intArrayOf(
                EGL14.EGL_WIDTH, width,
                EGL14.EGL_HEIGHT, height,
                EGL14.EGL_NONE
            )
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttribs, 0)
            if (surface == EGL14.EGL_NO_SURFACE) return null
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null

            val program = buildProgram(BlackHoleGLView.VERTEX_SHADER, BlackHoleGLView.FRAGMENT_SHADER)
            if (program == 0) return null

            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0.02f, 0.02f, 0.022f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)

            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uRes"), width.toFloat(), height.toFloat())
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uTime"), time)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uTilt"), tiltX, tiltY)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uFlash"), flash)

            val noise = createNoiseTexture()
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noise)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uNoise"), 1)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)

            val quad = quadBuffer()
            val posSlot = GLES20.glGetAttribLocation(program, "aPos")
            GLES20.glEnableVertexAttribArray(posSlot)
            GLES20.glVertexAttribPointer(posSlot, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()

            return readPixels(width, height, dim)
        } catch (e: Exception) {
            Log.e(TAG, "render failed: ${e.message}")
            return null
        } finally {
            display?.let { d ->
                EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                surface?.let { if (it != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(d, it) }
                context?.let { if (it != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(d, it) }
                EGL14.eglTerminate(d)
            }
        }
    }

    private fun readPixels(width: Int, height: Int, dim: Float): Bitmap {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
        buffer.position(0)

        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val row = height - 1 - y
            val base = row * width
            for (x in 0 until width) {
                val r = ((buffer.get().toInt() and 0xFF) * dim).toInt()
                val g = ((buffer.get().toInt() and 0xFF) * dim).toInt()
                val b = ((buffer.get().toInt() and 0xFF) * dim).toInt()
                buffer.get()
                pixels[base + x] = (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun quadBuffer(): FloatBuffer {
        val buffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
        return buffer
    }

    private fun createNoiseTexture(): Int {
        val size = 256
        val random = java.util.Random(1234)
        val bytes = ByteArray(size * size)
        random.nextBytes(bytes)
        val data = ByteBuffer.allocateDirect(size * size).order(ByteOrder.nativeOrder())
        data.put(bytes).position(0)

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0])
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, size, size, 0,
            GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, data
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
        return textures[0]
    }

    private fun buildProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        if (vertex == 0 || fragment == 0) return 0
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, vertex)
        GLES20.glAttachShader(id, fragment)
        GLES20.glLinkProgram(id)
        val status = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            Log.e(TAG, "link failed: " + GLES20.glGetProgramInfoLog(id))
            GLES20.glDeleteProgram(id)
            return 0
        }
        return id
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            Log.e(TAG, "compile failed: " + GLES20.glGetShaderInfoLog(shader))
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }
}
