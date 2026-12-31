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

            val program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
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

    private const val VERTEX_SHADER = """
attribute vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""

    private const val FRAGMENT_SHADER = """
precision highp float;

uniform vec2 uRes;
uniform float uTime;
uniform vec2 uTilt;
uniform float uFlash;
uniform sampler2D uNoise;

const float RS = 1.0;
const float DISK_IN = 3.0;
const float DISK_OUT = 15.0;
const float CAM_DIST = 27.0;
const int STEPS = 52;

// value-noise одним сэмплом текстуры (билинейная фильтрация делает интерполяцию)
float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return texture2D(uNoise, (i + u + 0.5) / 256.0).r;
}

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

// мало октав: на телефоне это главный расход
float fbm2(vec2 p) {
    return noise(p) * 0.65 + noise(p * 2.13 + 7.1) * 0.35;
}

float fbm3(vec2 p) {
    return noise(p) * 0.55 + noise(p * 2.07 + 3.3) * 0.28 + noise(p * 4.1 + 9.7) * 0.17;
}

vec3 diskColor(float t) {
    vec3 hot  = vec3(1.00, 0.96, 0.86);
    vec3 mid  = vec3(1.00, 0.66, 0.28);
    vec3 cool = vec3(0.55, 0.19, 0.04);
    return t < 0.5 ? mix(hot, mid, t * 2.0) : mix(mid, cool, (t - 0.5) * 2.0);
}

void main() {
    vec2 p = (gl_FragCoord.xy * 2.0 - uRes) / min(uRes.x, uRes.y);

    float elev = 0.22 + uTilt.y * 0.10;
    float yaw = uTilt.x * 0.26;
    vec3 ro = vec3(0.0, sin(elev) * CAM_DIST, cos(elev) * CAM_DIST);
    float cy = cos(yaw), sy = sin(yaw);
    ro = vec3(ro.x * cy + ro.z * sy, ro.y, -ro.x * sy + ro.z * cy);

    vec3 ww = normalize(-ro);
    vec3 uu = normalize(cross(vec3(0.0, 1.0, 0.0), ww));
    vec3 vv = cross(ww, uu);
    vec3 rd = normalize(p.x * uu + p.y * vv + 1.75 * ww);

    vec3 pos = ro;
    vec3 dir = rd;
    vec3 hvec = cross(pos, dir);
    float h2 = dot(hvec, hvec);

    vec3 col = vec3(0.0);
    float trans = 1.0;
    float captured = 0.0;

    for (int i = 0; i < STEPS; i++) {
        float r2 = dot(pos, pos);
        float r = sqrt(r2);
        if (r < RS) { captured = 1.0; break; }
        if (r > 40.0 && dot(pos, dir) > 0.0) break;

        float dt = clamp(0.095 * r, 0.035, 1.4);
        vec3 prev = pos;
        vec3 acc = -1.5 * h2 * pos / (r2 * r2 * r);
        dir = normalize(dir + acc * dt);
        pos += dir * dt;

        if (prev.y * pos.y < 0.0) {
            float k = prev.y / (prev.y - pos.y);
            vec3 hit = mix(prev, pos, k);
            float rr = length(hit.xz);
            if (rr > DISK_IN && rr < DISK_OUT * 1.25) {
                float u = (rr - DISK_IN) / (DISK_OUT - DISK_IN);

                float spin = uTime * 3.4 / pow(rr, 1.5);
                float cs = cos(spin);
                float sn = sin(spin);
                vec2 rp = vec2(hit.x * cs - hit.z * sn, hit.x * sn + hit.z * cs);

                float ragged = (fbm2(rp * 0.28 + 3.1) - 0.5) * 1.15
                             + (fbm2(rp * 1.05) - 0.5) * 0.45;
                u += ragged * u * u * 0.75;

                float rings = fbm3(vec2(rr * 5.0, spin * 1.30));
                float rings2 = fbm2(vec2(rr * 11.0, spin * 0.80));
                float blobs = fbm2(rp * 0.9);
                float turb = rings * 0.44 + rings2 * 0.18 + blobs * 0.20;
                float dens = 0.72 * (0.62 + 0.45 * smoothstep(0.26, 0.78, turb));
                float f1 = mix(0.75, 1.0, rings2);

                float radial = smoothstep(0.0, 0.03, u) * (1.0 - smoothstep(0.55, 1.0, u));
                dens *= radial;

                float vorb = min(0.72, 0.42 / sqrt(max(rr - RS, 0.35)));
                vec3 vdir = normalize(vec3(-hit.z, 0.0, hit.x));
                float dop = 1.0 + 1.9 * clamp(dot(vdir, -dir), -1.0, 1.0) * vorb;
                dop = pow(max(dop, 0.05), 1.7);

                vec3 emit = diskColor(clamp(u * 1.30, 0.0, 1.0)) * (0.55 + 0.75 * f1);
                float a = clamp(dens * 0.95 + 0.05, 0.0, 1.0);
                col += trans * emit * dop * a * 1.15 * (1.0 + uFlash * 2.0);
                trans *= (1.0 - a * 0.75);
                if (trans < 0.02) break;
            }
        }
    }

    vec3 escDir = normalize(dir);
    vec2 sky = escDir.xz / (1.0 + abs(escDir.y)) * 2.4;
    float c1 = fbm2(sky * 1.6 + vec2(uTime * 0.006, 0.0));
    float c2 = fbm2(sky * 4.4 - vec2(0.0, uTime * 0.010));
    float dust = smoothstep(0.30, 0.92, c1 * 0.70 + c2 * 0.30);
    vec3 dustCol = mix(vec3(0.42, 0.55, 0.85), vec3(0.92, 0.96, 1.0), c2);
    vec3 bg = vec3(0.006, 0.008, 0.014) + dustCol * dust * 0.5;

    vec2 sc = sky * 190.0;
    vec2 sid = floor(sc);
    vec2 sfr = fract(sc) - 0.5;
    float star = smoothstep(0.10, 0.0, length(sfr)) * step(0.992, hash(sid + 7.0)) * 1.6;
    star *= smoothstep(0.45, 0.9, c2);
    bg += vec3(0.80, 0.88, 1.0) * star;

    vec3 outc = mix(bg, vec3(0.0), captured) + col;

    float d = length(p);
    outc += vec3(0.55, 0.32, 0.10) * 0.022 * exp(-d * d * 3.2) * (1.0 - captured);
    outc += vec3(1.0, 0.62, 0.24) * uFlash * 0.16 * exp(-d * d * 3.0) * (1.0 - captured);

    outc = pow(max(outc, 0.0), vec3(1.06));
    outc *= 1.0 - 0.22 * smoothstep(0.9, 1.9, length(p));

    gl_FragColor = vec4(outc, 1.0);
}
"""
}
