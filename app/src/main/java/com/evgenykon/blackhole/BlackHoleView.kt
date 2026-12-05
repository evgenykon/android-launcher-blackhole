package com.evgenykon.blackhole

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Чёрная дыра с аккреционным диском, целиком на Canvas.
 *
 * Лёгкость: никаких текстур, bitmap-фонов и libGDX. Частицы диска — один
 * FloatArray, сгруппированный в 8 буферов (4 яркости × 2 половины), поэтому
 * кадр стоит 8 вызовов drawLines + 2 круга. Параллакс и встряхивания читаются
 * с одного акселерометра, слушатель снимается в onPause.
 */
class BlackHoleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs), SensorEventListener, Choreographer.FrameCallback {

    private val choreographer = Choreographer.getInstance()
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val density = resources.displayMetrics.density

    private val particleCount = 620
    private val spawnAngle = FloatArray(particleCount)
    private val radiusUnit = FloatArray(particleCount)
    private val angularSpeed = FloatArray(particleCount)
    private val thickness = FloatArray(particleCount)
    private val trail = FloatArray(particleCount)
    private val bucket = IntArray(particleCount)

    private val tailX = FloatArray(particleCount)
    private val tailY = FloatArray(particleCount)
    private val headX = FloatArray(particleCount)
    private val headY = FloatArray(particleCount)
    private val depth = FloatArray(particleCount)

    /** 0..3 — задняя половина, 4..7 — передняя. */
    private val lineBuffers = Array(8) { FloatArray(particleCount * 4) }
    private val lineCounts = IntArray(8)

    private val particlePaints = Array(4) { index ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = density * when (index) {
                0 -> 1.2f
                1 -> 1.5f
                2 -> 1.9f
                else -> 2.3f
            }
            color = when (index) {
                0 -> Color.argb(PARTICLE_ALPHA[0], 0x8A, 0x46, 0x12)
                1 -> Color.argb(PARTICLE_ALPHA[1], 0xC4, 0x77, 0x22)
                2 -> Color.argb(PARTICLE_ALPHA[2], 0xF0, 0xAD, 0x4A)
                else -> Color.argb(PARTICLE_ALPHA[3], 0xFF, 0xF6, 0xE0)
            }
        }
    }

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density * 1.1f
        color = Color.argb(200, 0xFF, 0xE9, 0xC4)
    }
    private val rimGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density * 6f
        color = Color.argb(26, 0xFF, 0xC9, 0x7A)
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = density * 1.8f
        color = Color.WHITE
    }
    private val diskPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Сплошная «подложка» диска: круглый радиальный градиент, сжимается по Y. */
    private var diskTexture: Bitmap? = null

    private val sparkCount = 44
    private val sparkX = FloatArray(sparkCount)
    private val sparkY = FloatArray(sparkCount)
    private val sparkVX = FloatArray(sparkCount)
    private val sparkVY = FloatArray(sparkCount)
    private val sparkLife = FloatArray(sparkCount)
    private val sparkBuffer = FloatArray(sparkCount * 4)

    private var haloShader: Shader? = null
    private var horizonRadius = 0f

    private var running = false
    private var lastFrameNanos = 0L
    private var elapsed = 0f

    private var tiltX = 0f
    private var tiltY = 0f
    private var smoothX = 0f
    private var smoothY = 0f
    private var squash = DEFAULT_SQUASH
    private var roll = 0f
    private var holeX = 0f
    private var holeY = 0f

    private val gravity = FloatArray(3)
    private var hasGravity = false
    private var hasSensor = accelerometer != null
    private var flash = 0f
    private var lastShakeAt = 0L

    init {
        val random = Random(20260101)
        for (i in 0 until particleCount) {
            val u = random.nextFloat()
            val radius = INNER_RADIUS + (OUTER_RADIUS - INNER_RADIUS) * Math.pow(u.toDouble(), 1.35).toFloat()
            radiusUnit[i] = radius
            spawnAngle[i] = random.nextFloat() * (Math.PI * 2).toFloat()
            angularSpeed[i] = 2.1f / Math.pow(radius.toDouble(), 1.5).toFloat()
            thickness[i] = (random.nextFloat() - 0.5f) * 0.09f
            trail[i] = 0.18f + random.nextFloat() * 0.22f
            bucket[i] = (3 - (u * 3.4f).toInt()).coerceIn(0, 3)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    fun start() {
        if (running || !isAttachedToWindow) return
        running = true
        lastFrameNanos = 0L
        if (hasSensor) {
            sensorManager?.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        }
        choreographer.postFrameCallback(this)
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager?.unregisterListener(this)
        choreographer.removeFrameCallback(this)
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

    // ---------------------------------------------------------------- sensors

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]

        if (!hasGravity) {
            gravity[0] = ax
            gravity[1] = ay
            gravity[2] = az
            hasGravity = true
        } else {
            val a = 0.86f
            gravity[0] = gravity[0] * a + ax * (1 - a)
            gravity[1] = gravity[1] * a + ay * (1 - a)
            gravity[2] = gravity[2] * a + az * (1 - a)
        }

        // Резкий толчок = высокочастотная составляющая ускорения.
        val hx = ax - gravity[0]
        val hy = ay - gravity[1]
        val hz = az - gravity[2]
        val impulse = sqrt(hx * hx + hy * hy + hz * hz)
        if (impulse > SHAKE_THRESHOLD) {
            triggerFlash()
        }

        // Наклон устройства: направление гравитации в осях экрана.
        tiltX = (-gravity[0] / SensorManager.GRAVITY_EARTH * 1.9f).coerceIn(-1f, 1f)
        tiltY = (gravity[1] / SensorManager.GRAVITY_EARTH * 1.9f).coerceIn(-1f, 1f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun triggerFlash() {
        val now = SystemClock.uptimeMillis()
        if (now - lastShakeAt < SHAKE_COOLDOWN_MS) return
        lastShakeAt = now
        flash = 1f
        spawnSparks()
        if (!running) invalidate()
    }

    private fun spawnSparks() {
        val random = if (hasSensor) Random(System.nanoTime()) else Random(7)
        val cx = holeX
        val cy = holeY
        for (i in 0 until sparkCount) {
            val angle = random.nextFloat() * (Math.PI * 2).toFloat()
            val r = horizonRadius * (1.45f + random.nextFloat() * 2.5f)
            val px = cos(angle) * r
            val py = sin(angle) * r * squash
            val speed = horizonRadius * (1.4f + random.nextFloat() * 2.6f)
            sparkX[i] = cx + px
            sparkY[i] = cy + py
            sparkVX[i] = cos(angle) * speed
            sparkVY[i] = sin(angle) * speed * squash
            sparkLife[i] = 1f
        }
    }

    // ---------------------------------------------------------------- animation

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (lastFrameNanos == 0L) 0f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
        lastFrameNanos = frameTimeNanos

        step(dt)
        invalidate()
        choreographer.postFrameCallback(this)
    }

    private fun step(dt: Float) {
        elapsed += dt

        if (!hasSensor) {
            // Эмулятор / устройство без акселерометра: живой, но спокойный дрейф.
            tiltX = sin(elapsed * 0.31f) * 0.5f
            tiltY = cos(elapsed * 0.23f) * 0.4f
        }

        val k = if (dt == 0f) 0f else 1f - exp(-dt * 5.5f)
        smoothX += (tiltX - smoothX) * k
        smoothY += (tiltY - smoothY) * k

        if (flash > 0f) {
            flash *= exp(-dt * 1.9f)
            if (flash < 0.004f) flash = 0f
        }

        holeX = width * 0.5f + smoothX * horizonRadius * 0.6f
        holeY = height * 0.5f + smoothY * horizonRadius * 0.45f
        squash = (DEFAULT_SQUASH + smoothY * 0.16f).coerceIn(0.08f, 0.6f)
        roll = smoothX * 0.12f

        for (i in 0 until sparkCount) {
            if (sparkLife[i] <= 0f) continue
            sparkLife[i] -= dt * 1.7f
            if (sparkLife[i] < 0f) {
                sparkLife[i] = 0f
                continue
            }
            sparkX[i] += sparkVX[i] * dt
            sparkY[i] += sparkVY[i] * dt
            sparkVX[i] *= 0.985f
            sparkVY[i] *= 0.985f
        }
    }

    // ---------------------------------------------------------------- drawing

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        horizonRadius = min(w, h) * 0.105f
        holeX = w * 0.5f
        holeY = h * 0.5f
        val glowRadius = horizonRadius * 5.4f
        haloShader = RadialGradient(
            0f, 0f, glowRadius,
            intArrayOf(
                Color.argb(0, 0xFF, 0xC4, 0x6B),
                Color.argb(48, 0xFF, 0xC4, 0x6B),
                Color.argb(26, 0xFF, 0x9A, 0x3D),
                Color.argb(8, 0xFF, 0x7A, 0x1A),
                Color.argb(0, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.18f, 0.32f, 0.6f, 1f),
            Shader.TileMode.CLAMP
        )
        haloPaint.shader = haloShader

        diskTexture?.recycle()
        diskTexture = buildDiskTexture(horizonRadius * OUTER_RADIUS)
    }

    /**
     * Радиальный градиент от внутреннего края диска к внешнему. Готовится один раз
     * при изменении размера, поэтому в кадре это один drawBitmap вместо десятков
     * drawOval: при наклоне текстура просто сжимается по вертикали.
     */
    private fun buildDiskTexture(outerPx: Float): Bitmap {
        val size = (outerPx * 2f).toInt().coerceAtLeast(4)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = size / 2f
        val shader = RadialGradient(
            center, center, center,
            intArrayOf(
                Color.argb(0, 0xFF, 0xF2, 0xD2),
                Color.argb(0, 0xFF, 0xF2, 0xD2),
                Color.argb(120, 0xFF, 0xF2, 0xD2),
                Color.argb(200, 0xFF, 0xE2, 0xB0),
                Color.argb(190, 0xFF, 0xC9, 0x6A),
                Color.argb(120, 0xD8, 0x8A, 0x2A),
                Color.argb(45, 0xA0, 0x50, 0x14),
                Color.argb(0, 0x80, 0x30, 0x08)
            ),
            floatArrayOf(0f, 0.30f, 0.335f, 0.37f, 0.45f, 0.60f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(center, center, center, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
        return bitmap
    }

    override fun onDraw(canvas: Canvas) {
        val radius = horizonRadius
        if (radius <= 0f) return

        val cx = holeX
        val cy = holeY

        // 1. Мягкое свечение вокруг горизонта.
        canvas.save()
        canvas.translate(cx, cy)
        haloPaint.shader = haloShader
        canvas.drawCircle(0f, 0f, radius * 5.4f, haloPaint)
        canvas.restore()

        // 2. Сплошная подложка диска (сжимается по вертикали = проекция наклонной плоскости).
        diskTexture?.let { texture ->
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(1f, squash)
            canvas.rotate(Math.toDegrees(roll.toDouble()).toFloat())
            canvas.drawBitmap(texture, -texture.width / 2f, -texture.height / 2f, diskPaint)
            canvas.restore()
        }

        // 3. Геометрия частиц.
        val n = particleCount
        val cosRoll = cos(roll)
        val sinRoll = sin(roll)
        val sq = squash
        for (i in 0 until n) {
            val angle = spawnAngle[i] + angularSpeed[i] * elapsed
            val delta = angularSpeed[i] * trail[i]
            val prev = angle - delta
            val rp = radiusUnit[i] * radius

            var px = cos(angle) * rp
            var py = sin(angle) * rp
            headX[i] = cx + px * cosRoll - py * sinRoll
            headY[i] = cy + (px * sinRoll + py * cosRoll) * sq + thickness[i] * radius

            px = cos(prev) * rp
            py = sin(prev) * rp
            tailX[i] = cx + px * cosRoll - py * sinRoll
            tailY[i] = cy + (px * sinRoll + py * cosRoll) * sq + thickness[i] * radius

            depth[i] = sin(angle)
        }

        for (b in 0 until 8) lineCounts[b] = 0
        for (i in 0 until n) {
            val slot = bucket[i] + if (depth[i] > 0f) 4 else 0
            val offset = lineCounts[slot]
            val buffer = lineBuffers[slot]
            buffer[offset] = tailX[i]
            buffer[offset + 1] = tailY[i]
            buffer[offset + 2] = headX[i]
            buffer[offset + 3] = headY[i]
            lineCounts[slot] = offset + 4
        }

        // 3. Задняя половина диска (за горизонтом событий).
        for (b in 0 until 4) drawBucket(canvas, b)

        // 4. Горизонт событий + фотонное кольцо.
        canvas.drawCircle(cx, cy, radius, horizonPaint)
        if (flash > 0f) {
            rimGlowPaint.color = Color.argb((34 + 70 * flash).toInt().coerceAtMost(255), 0xFF, 0xC9, 0x7A)
        }
        canvas.drawCircle(cx, cy, radius, rimGlowPaint)
        rimPaint.color = Color.argb((200 + 55 * flash).toInt().coerceAtMost(255), 0xFF, 0xE9, 0xC4)
        canvas.drawCircle(cx, cy, radius, rimPaint)

        // 5. Передняя половина диска.
        for (b in 4 until 8) drawBucket(canvas, b)

        // 6. Вспышки от толчков/встряхивания.
        if (flash > 0f) drawSparks(canvas, cx, cy, radius)
    }

    private fun drawBucket(canvas: Canvas, slot: Int) {
        val count = lineCounts[slot]
        if (count == 0) return
        val paint = particlePaints[slot % 4]
        if (flash > 0f) {
            val boost = (flash * 55).toInt()
            val baseAlpha = PARTICLE_ALPHA[slot % 4]
            paint.alpha = (baseAlpha + boost).coerceAtMost(255)
        } else {
            paint.alpha = PARTICLE_ALPHA[slot % 4]
        }
        canvas.drawLines(lineBuffers[slot], 0, count, paint)
    }

    private fun drawSparks(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        var count = 0
        for (i in 0 until sparkCount) {
            val life = sparkLife[i]
            if (life <= 0f) continue
            sparkBuffer[count] = sparkX[i]
            sparkBuffer[count + 1] = sparkY[i]
            sparkBuffer[count + 2] = sparkX[i] - sparkVX[i] * 0.05f
            sparkBuffer[count + 3] = sparkY[i] - sparkVY[i] * 0.05f
            count += 4
        }
        if (count > 0) {
            sparkPaint.alpha = (255 * flash).toInt().coerceIn(0, 255)
            canvas.drawLines(sparkBuffer, 0, count, sparkPaint)
        }

        val pulse = radius * (1.35f + (1f - flash) * 4.2f)
        pulsePaint.color = Color.argb((130 * flash).toInt().coerceIn(0, 255), 0xFF, 0xE2, 0xB4)
        pulsePaint.strokeWidth = density * 1.6f
        canvas.drawCircle(cx, cy, pulse, pulsePaint)

        pulsePaint.color = Color.argb((60 * flash).toInt().coerceIn(0, 255), 0xFF, 0xB1, 0x5C)
        pulsePaint.strokeWidth = density * 12f
        canvas.drawCircle(cx, cy, radius * 2.15f, pulsePaint)
    }

    companion object {
        private const val INNER_RADIUS = 1.45f
        private const val OUTER_RADIUS = 3.85f
        private const val DEFAULT_SQUASH = 0.245f
        private const val SHAKE_THRESHOLD = 2.2f
        private const val SHAKE_COOLDOWN_MS = 240L
        private val PARTICLE_ALPHA = intArrayOf(150, 190, 225, 255)
    }
}
