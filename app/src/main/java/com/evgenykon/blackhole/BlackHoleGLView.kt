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
 * Каждый пиксель — луч, который интегрируется в поле Шварцшильда
 * (a = -1.5·h²·p/r⁵), пересекает плоскость аккреционного диска и получает
 * излучение с учётом доплеровского усиления, температурного профиля и
 * фрактального шума. Никаких текстур, спрайтов и ассетов: только математика
 * на GPU. Поверхность рендерится в пониженном разрешении и растягивается —
 * это дешевле, а картинка всё равно мягкая из-за свечения.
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

    @Volatile private var time = 0f
    @Volatile private var tiltX = 0f
    @Volatile private var tiltY = 0f
    @Volatile private var smoothX = 0f
    @Volatile private var smoothY = 0f
    @Volatile private var flash = 0f

    private var running = false
    private var lastNanos = 0L
    private val gravity = FloatArray(3)
    private var hasGravity = false
    private var lastShakeAt = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastNanos == 0L) 0.016f
            else ((frameTimeNanos - lastNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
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
        buffer.put(
            floatArrayOf(
                -1f, -1f,
                1f, -1f,
                -1f, 1f,
                1f, 1f
            )
        ).position(0)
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
    }

    // -------------------------------------------------------------- renderer

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.02f, 0.02f, 0.022f, 1f)
        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (program == 0) return
        uRes = GLES20.glGetUniformLocation(program, "uRes")
        uTime = GLES20.glGetUniformLocation(program, "uTime")
        uTilt = GLES20.glGetUniformLocation(program, "uTilt")
        uFlash = GLES20.glGetUniformLocation(program, "uFlash")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (program == 0) return

        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uRes, width.toFloat(), height.toFloat())
        GLES20.glUniform1f(uTime, time)
        GLES20.glUniform2f(uTilt, smoothX, smoothY)
        GLES20.glUniform1f(uFlash, flash)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        val posSlot = GLES20.glGetAttribLocation(program, "aPos")
        GLES20.glEnableVertexAttribArray(posSlot)
        GLES20.glVertexAttribPointer(posSlot, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posSlot)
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
        private const val RENDER_SCALE = 0.72f
        private const val SHAKE_THRESHOLD = 2.2f
        private const val SHAKE_COOLDOWN_MS = 240L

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

const float RS = 1.0;          // радиус Шварцшильда
const float DISK_IN = 3.0;     // внутренний край диска, rs
const float DISK_OUT = 15.0;   // внешний край
const float CAM_DIST = 24.0;
const int STEPS = 128;

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash(i);
    float b = hash(i + vec2(1.0, 0.0));
    float c = hash(i + vec2(0.0, 1.0));
    float d = hash(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm(vec2 p) {
    float v = 0.0;
    float amp = 0.5;
    for (int i = 0; i < 5; i++) {
        v += amp * noise(p);
        p = p * 2.07 + vec2(1.7, 9.2);
        amp *= 0.5;
    }
    return v;
}

// Цвет по температуре: бело-золотой внутри, оранжево-янтарный снаружи.
vec3 diskColor(float t) {
    vec3 hot  = vec3(1.00, 0.96, 0.86);
    vec3 mid  = vec3(1.00, 0.66, 0.28);
    vec3 cool = vec3(0.55, 0.19, 0.04);
    return t < 0.5 ? mix(hot, mid, t * 2.0) : mix(mid, cool, (t - 0.5) * 2.0);
}

void main() {
    vec2 p = (gl_FragCoord.xy * 2.0 - uRes) / min(uRes.x, uRes.y);

    // --- камера: наклон телефона чуть меняет ракурс ---
    float elev = 0.40 + uTilt.y * 0.20;
    float yaw = uTilt.x * 0.26;
    vec3 ro = vec3(0.0, sin(elev) * CAM_DIST, cos(elev) * CAM_DIST);
    float cy = cos(yaw), sy = sin(yaw);
    ro = vec3(ro.x * cy + ro.z * sy, ro.y, -ro.x * sy + ro.z * cy);

    vec3 ww = normalize(-ro);
    vec3 uu = normalize(cross(vec3(0.0, 1.0, 0.0), ww));
    vec3 vv = cross(ww, uu);
    vec3 rd = normalize(p.x * uu + p.y * vv + 1.75 * ww);

    // --- интегрирование геодезической ---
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

        float dt = clamp(0.065 * r, 0.02, 1.1);
        vec3 prev = pos;
        vec3 acc = -1.5 * h2 * pos / (r2 * r2 * r);
        dir = normalize(dir + acc * dt);
        pos += dir * dt;

        // пересечение плоскости диска (y = 0)
        if (prev.y * pos.y < 0.0) {
            float k = prev.y / (prev.y - pos.y);
            vec3 hit = mix(prev, pos, k);
            float rr = length(hit.xz);
            if (rr > DISK_IN && rr < DISK_OUT * 1.25) {
                float u = (rr - DISK_IN) / (DISK_OUT - DISK_IN);

                // Дифференциальное вращение: поворот точки в плоскости диска
                // (без угла — значит без шва на ±pi). Внутренние орбиты быстрее.
                float spin = uTime * 3.4 / pow(rr, 1.5);
                float cs = cos(spin);
                float sn = sin(spin);
                vec2 rp = vec2(hit.x * cs - hit.z * sn, hit.x * sn + hit.z * cs);

                // Рваный край вращается вместе с диском: тот же повёрнутый rp.
                float ragged = (fbm(rp * 0.28 + 3.1) - 0.5) * 1.15
                             + (fbm(rp * 1.05) - 0.5) * 0.45;
                u += ragged * u * u * 0.75;
                // Плотный диск из тонких волокон вдоль орбит.
                // Координаты без угла: шва на ±pi нет.
                float rings = fbm(vec2(rr * 9.0, spin * 1.30));
                float rings2 = fbm(vec2(rr * 24.0, spin * 0.80));
                float blobs = fbm(rp * 1.2);
                // базовая плотность высокая, шум только чуть «разрыхляет» волокна
                float turb = rings * 0.46 + rings2 * 0.32 + blobs * 0.22;
                float dens = 0.72 * (0.55 + 0.60 * smoothstep(0.28, 0.72, turb));
                float f1 = mix(0.65, 1.0, rings2);

                // профиль яркости: горячий внутренний край, плавное затухание
                float radial = smoothstep(0.0, 0.03, u) * (1.0 - smoothstep(0.55, 1.0, u));
                dens *= radial;

                // доплеровское усиление: диск вращается, приближающаяся сторона ярче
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

    // Фон: бело-голубые пылевые облака + редкие звёзды.
    vec3 escDir = normalize(dir);
    // гномоническая проекция: непрерывна, без разрыва на ±pi
    vec2 sky = escDir.xz / (1.0 + abs(escDir.y)) * 2.4;
    float c1 = fbm(sky * 1.6 + vec2(uTime * 0.006, 0.0));
    float c2 = fbm(sky * 4.4 - vec2(0.0, uTime * 0.010));
    float c3 = fbm(sky * 9.0 + vec2(3.7, 1.9));
    float dust = smoothstep(0.30, 0.92, c1 * 0.58 + c2 * 0.28 + c3 * 0.14);
    vec3 dustCol = mix(vec3(0.42, 0.55, 0.85), vec3(0.92, 0.96, 1.0), c2);
    vec3 bg = vec3(0.006, 0.008, 0.014) + dustCol * dust * 0.42;

    // звёзды: редкие точки по тому же направлению
    vec2 sc = sky * 190.0;
    vec2 sid = floor(sc);
    vec2 sfr = fract(sc) - 0.5;
    float sh = hash(sid + 7.0);
    float star = smoothstep(0.10, 0.0, length(sfr)) * step(0.992, sh) * 1.6;
    star *= smoothstep(0.45, 0.9, c2);
    bg += vec3(0.80, 0.88, 1.0) * star;

    vec3 outc = mix(bg, vec3(0.0), captured) + col * (1.0 - captured * 0.85);

    // Мягкое свечение вокруг горизонта и вспышка от толчка.
    float d = length(p);
    outc += vec3(0.55, 0.32, 0.10) * 0.022 * exp(-d * d * 3.2) * (1.0 - captured);
    // вспышка светит диском, а не заливает тень
    outc += vec3(1.0, 0.62, 0.24) * uFlash * 0.16 * exp(-d * d * 3.0) * (1.0 - captured);

    // Тонмаппинг и очень слабая виньетка.
    outc = pow(max(outc, 0.0), vec3(1.06));
    outc *= 1.0 - 0.22 * smoothstep(0.9, 1.9, length(p));

    gl_FragColor = vec4(outc, 1.0);
}
"""
    }
}
