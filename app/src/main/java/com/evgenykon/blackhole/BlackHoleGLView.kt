package com.evgenykon.blackhole

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Чёрная дыра, трассированная в фрагментном шейдере (GLES 2.0).
 *
 * Производительность:
 *  - сцена рендерится в FBO уменьшенного разрешения и растягивается на экран
 *    (на телефоне это в 2-4 раза дешевле, картинка мягкая и так);
 *  - разрешение адаптивное: держим кадр около 16 мс, опускаясь до 0.35 и
 *    поднимаясь до 0.85 от нативного;
 *  - в шейдере мало октав шума и ранний выход из марша.
 */
class BlackHoleGLView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer, SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val hasSensor = accelerometer != null
    private val choreographer = Choreographer.getInstance()

    private var program = 0
    private var uRes = 0
    private var uTime = 0
    private var uTilt = 0
    private var uFlash = 0
    private var quad: FloatBuffer? = null

    private var fbo = 0
    private var fboTexture = 0
    private var fboWidth = 0
    private var fboHeight = 0
    private var blitProgram = 0
    private var blitTexture = 0
    private var blitPos = 0
    private var noiseTexture = 0
    private var uNoise = 0
    private var lastDrawAt = 0L

    @Volatile private var time = 0f
    @Volatile private var tiltX = 0f
    @Volatile private var tiltY = 0f
    @Volatile private var smoothX = 0f
    @Volatile private var smoothY = 0f
    @Volatile private var flash = 0f

    /** Колбэк для оверлея отладки: fps и текущий масштаб. */
    @Volatile var statsListener: ((String) -> Unit)? = null

    /** Доля от нативного разрешения; подстраивается по времени кадра. */
    @Volatile private var renderScale = 0.5f

    private var running = false
    private var lastNanos = 0L
    private var avgFrame = 0.016f
    private var lastAdaptAt = 0L
    private var framesSinceLog = 0
    private var logStartedAt = 0L

    private val gravity = FloatArray(3)
    private var hasGravity = false
    private var lastShakeAt = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastNanos == 0L) 0.016f
            else ((frameTimeNanos - lastNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
            lastNanos = frameTimeNanos
            step(dt)
            requestRender()
            choreographer.postFrameCallback(this)
        }
    }

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
        val buffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
        quad = buffer
    }

    // ------------------------------------------------------------- lifecycle

    fun start() {
        if (running) return
        running = true
        lastNanos = 0L
        onResume()
        if (hasSensor) {
            sensorManager?.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        }
        choreographer.postFrameCallback(frameCallback)
    }

    fun stop() {
        if (!running) return
        running = false
        choreographer.removeFrameCallback(frameCallback)
        sensorManager?.unregisterListener(this)
        onPause()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (windowVisibility == VISIBLE) start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) start() else stop()
    }

    // --------------------------------------------------------------- sensors

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]

        if (!hasGravity) {
            gravity[0] = ax; gravity[1] = ay; gravity[2] = az
            hasGravity = true
        } else {
            val a = 0.86f
            gravity[0] = gravity[0] * a + ax * (1 - a)
            gravity[1] = gravity[1] * a + ay * (1 - a)
            gravity[2] = gravity[2] * a + az * (1 - a)
        }

        val hx = ax - gravity[0]
        val hy = ay - gravity[1]
        val hz = az - gravity[2]
        if (sqrt(hx * hx + hy * hy + hz * hz) > SHAKE_THRESHOLD) triggerFlash()

        tiltX = (-gravity[0] / SensorManager.GRAVITY_EARTH * 1.9f).coerceIn(-1f, 1f)
        tiltY = (gravity[1] / SensorManager.GRAVITY_EARTH * 1.9f).coerceIn(-1f, 1f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun triggerFlash() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastShakeAt < SHAKE_COOLDOWN_MS) return
        lastShakeAt = now
        flash = 1f
    }

    private fun step(dt: Float) {
        time += dt
        if (!hasSensor) {
            tiltX = kotlin.math.sin(time * 0.31f) * 0.5f
            tiltY = kotlin.math.cos(time * 0.23f) * 0.4f
        }
        val k = if (dt == 0f) 0f else 1f - exp(-dt * 4.5f)
        smoothX += (tiltX - smoothX) * k
        smoothY += (tiltY - smoothY) * k
        if (flash > 0f) {
            flash *= exp(-dt * 2.6f)
            if (flash < 0.005f) flash = 0f
        }
        adaptQuality()
    }

    /** Держим кадр ~16 мс: слишком медленно — понижаем разрешение, быстро — повышаем. */
    private fun adaptQuality() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAdaptAt < 1500) return
        lastAdaptAt = now
        renderScale = when {
            avgFrame > 0.0180f -> (renderScale - 0.03f).coerceAtLeast(MIN_SCALE)
            avgFrame < 0.0164f -> (renderScale + 0.03f).coerceAtMost(MAX_SCALE)
            else -> renderScale
        }
    }

    // -------------------------------------------------------------- renderer

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.02f, 0.02f, 0.022f, 1f)
        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        blitProgram = buildProgram(BLIT_VERTEX, BLIT_FRAGMENT)
        if (program == 0) return
        uRes = GLES20.glGetUniformLocation(program, "uRes")
        uTime = GLES20.glGetUniformLocation(program, "uTime")
        uTilt = GLES20.glGetUniformLocation(program, "uTilt")
        uFlash = GLES20.glGetUniformLocation(program, "uFlash")
        uNoise = GLES20.glGetUniformLocation(program, "uNoise")
        noiseTexture = createNoiseTexture()
        blitTexture = GLES20.glGetUniformLocation(blitProgram, "uTex")
        blitPos = GLES20.glGetAttribLocation(blitProgram, "aPos")
        logStartedAt = android.os.SystemClock.elapsedRealtime()
        framesSinceLog = 0
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) return
        val nowNanos = System.nanoTime()
        if (lastDrawAt != 0L) {
            val real = ((nowNanos - lastDrawAt) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.5f)
            avgFrame += (real - avgFrame) * 0.1f
        }
        lastDrawAt = nowNanos
        val w = (width * renderScale).toInt().coerceAtLeast(64)
        val h = (height * renderScale).toInt().coerceAtLeast(64)
        if (w != fboWidth || h != fboHeight) recreateFbo(w, h)

        // 1. Сцена в текстуру уменьшенного размера.
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uRes, w.toFloat(), h.toFloat())
        GLES20.glUniform1f(uTime, time)
        GLES20.glUniform2f(uTilt, smoothX, smoothY)
        GLES20.glUniform1f(uFlash, flash)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseTexture)
        GLES20.glUniform1i(uNoise, 1)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        val posSlot = GLES20.glGetAttribLocation(program, "aPos")
        GLES20.glEnableVertexAttribArray(posSlot)
        GLES20.glVertexAttribPointer(posSlot, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posSlot)

        // 2. Растягиваем текстуру на весь экран (дешёвый проход).
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(blitProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexture)
        GLES20.glUniform1i(blitTexture, 0)
        GLES20.glEnableVertexAttribArray(blitPos)
        GLES20.glVertexAttribPointer(blitPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(blitPos)

        framesSinceLog++
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - logStartedAt >= 5000) {
            val fps = framesSinceLog * 1000f / (now - logStartedAt)
            val text = String.format("%.0f fps · scale %.2f · %.1f ms", fps, renderScale, avgFrame * 1000f)
            Log.i(TAG, text)
            statsListener?.invoke(text)
            framesSinceLog = 0
            logStartedAt = now
        }
    }

    /** 256x256 случайная текстура: value-noise одним сэмплом вместо четырёх hash. */
    private fun createNoiseTexture(): Int {
        val size = 256
        val random = java.util.Random(1234)
        val data = ByteBuffer.allocateDirect(size * size).order(ByteOrder.nativeOrder())
        val bytes = ByteArray(size * size)
        random.nextBytes(bytes)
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

    private fun recreateFbo(w: Int, h: Int) {
        if (fbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(fboTexture), 0)
            fbo = 0
        }
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        fboTexture = textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexture)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val buffers = IntArray(1)
        GLES20.glGenFramebuffers(1, buffers, 0)
        fbo = buffers[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, fboTexture, 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "fbo incomplete: $status")
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        fboWidth = w
        fboHeight = h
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

    companion object {
        private const val TAG = "BlackHoleGL"
        private const val MIN_SCALE = 0.35f
        private const val MAX_SCALE = 0.60f
        private const val SHAKE_THRESHOLD = 2.2f
        private const val SHAKE_COOLDOWN_MS = 240L

        private const val VERTEX_SHADER = """
attribute vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""

        private const val BLIT_VERTEX = """
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        private const val BLIT_FRAGMENT = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uTex;
void main() { gl_FragColor = vec4(texture2D(uTex, vUv).rgb, 1.0); }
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

    float elev = 0.30 + uTilt.y * 0.14;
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

                float rings = fbm3(vec2(rr * 9.0, spin * 1.30));
                float rings2 = fbm2(vec2(rr * 24.0, spin * 0.80));
                float blobs = fbm2(rp * 1.2);
                float turb = rings * 0.46 + rings2 * 0.32 + blobs * 0.22;
                float dens = 0.72 * (0.55 + 0.60 * smoothstep(0.28, 0.72, turb));
                float f1 = mix(0.65, 1.0, rings2);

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

    vec3 outc = mix(bg, vec3(0.0), captured) + col * (1.0 - captured * 0.85);

    float d = length(p);
    outc += vec3(0.55, 0.32, 0.10) * 0.022 * exp(-d * d * 3.2) * (1.0 - captured);
    outc += vec3(1.0, 0.62, 0.24) * uFlash * 0.16 * exp(-d * d * 3.0) * (1.0 - captured);

    outc = pow(max(outc, 0.0), vec3(1.06));
    outc *= 1.0 - 0.22 * smoothstep(0.9, 1.9, length(p));

    gl_FragColor = vec4(outc, 1.0);
}
"""
    }
}
