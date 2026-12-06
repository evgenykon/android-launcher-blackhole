package com.evgenykon.blackhole

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min
import kotlin.random.Random

/**
 * Расширяющийся чёрный круг с туманом по краю.
 * Рисуется градиентами и вращающимися «клочками» — без блюра и текстур.
 */
class MistCircleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private var progress = 0f
    private var maxRadius = 0f
    private var centerX = 0f
    private var centerY = 0f
    private var time = 0f

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wispPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var discShader: Shader? = null
    private var shaderRadius = 0f

    private class Wisp(val angle: Float, val radiusFactor: Float, val length: Float, val speed: Float, val alpha: Int)

    private val wisps = ArrayList<Wisp>(64).apply {
        val random = Random(4242)
        repeat(52) {
            add(
                Wisp(
                    angle = random.nextFloat() * 6.2832f,
                    radiusFactor = 0.94f + random.nextFloat() * 0.18f,
                    length = 0.06f + random.nextFloat() * 0.16f,
                    speed = 0.05f + random.nextFloat() * 0.18f,
                    alpha = 18 + random.nextInt(46)
                )
            )
        }
    }

    private var animator: ValueAnimator? = null

    fun prepare(cx: Float, cy: Float, radius: Float) {
        centerX = cx
        centerY = cy
        maxRadius = radius
        buildShader()
    }

    fun animateTo(target: Float, duration: Long, from: Float, onEnd: (() -> Unit)? = null) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(from, target).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                progress = it.animatedValue as Float
                time += 0.016f
                invalidate()
            }
            if (onEnd != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) = onEnd()
                })
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        buildShader()
    }

    private fun buildShader() {
        if (maxRadius <= 0f) return
        val radius = maxRadius
        shaderRadius = radius
        discShader = RadialGradient(
            centerX, centerY, radius,
            intArrayOf(
                Color.argb(246, 0, 0, 0),
                Color.argb(244, 0, 0, 0),
                Color.argb(232, 2, 2, 3),
                Color.argb(150, 4, 4, 6),
                Color.argb(0, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.72f, 0.9f, 0.965f, 1f),
            Shader.TileMode.CLAMP
        )
        discPaint.shader = discShader
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (progress <= 0.001f || maxRadius <= 0f) return
        if (discShader == null || shaderRadius != maxRadius) buildShader()

        val radius = maxRadius * progress
        val scale = radius / maxRadius
        canvas.save()
        canvas.scale(scale, scale, centerX, centerY)

        // 1. Туман: клочья, вращающиеся по краю круга.
        for (wisp in wisps) {
            val angle = wisp.angle + time * wisp.speed
            val start = (angle - wisp.length * 0.5f)
            val sweep = wisp.length
            val r = maxRadius * wisp.radiusFactor
            wispPaint.color = Color.argb((wisp.alpha * progress).toInt(), 0xB9, 0xC6, 0xD6)
            wispPaint.strokeWidth = density * (1.2f + 2.2f * (wisp.radiusFactor - 0.94f) / 0.18f)
            val left = centerX - r
            val top = centerY - r
            val rectF = android.graphics.RectF(left, top, centerX + r, centerY + r)
            canvas.drawArc(rectF, Math.toDegrees(start.toDouble()).toFloat(), Math.toDegrees(sweep.toDouble()).toFloat(), false, wispPaint)
        }

        // 2. Сам диск с растушёванным краем.
        discPaint.shader = discShader
        canvas.drawCircle(centerX, centerY, maxRadius, discPaint)

        canvas.restore()

        // 3. Тонкая светящаяся кромка.
        wispPaint.color = Color.argb((70 * progress).toInt(), 0xE8, 0xD6, 0xB4)
        wispPaint.strokeWidth = density * 1.2f
        canvas.drawCircle(centerX, centerY, radius, wispPaint)
    }

    /** Вызывается тикером из оверлея: туман живёт, пока круг открыт. */
    fun tick() {
        time += 0.016f
        invalidate()
    }
}

/**
 * Оверлей быстрого доступа: круг с туманом и сетка 4×4 с иконками.
 * Набор приложений хранится в SharedPreferences, меняется долгим тапом по ячейке.
 */
class QuickGridOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val mist = MistCircleView(context)
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val customizeButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_customize)
        background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_round_button)
        alpha = 0.55f
        scaleType = ImageView.ScaleType.CENTER
        setPadding((8 * resources.displayMetrics.density).toInt(), (8 * resources.displayMetrics.density).toInt(),
                   (8 * resources.displayMetrics.density).toInt(), (8 * resources.displayMetrics.density).toInt())
    }
    private val grid = GridLayout(context).apply {
        columnCount = COLUMNS
        rowCount = ROWS
        alignmentMode = GridLayout.ALIGN_BOUNDS
    }
    private val density = resources.displayMetrics.density
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val cells = ArrayList<Cell>(SLOTS)
    private var repository: AppRepository? = null
    private var allApps: List<AppEntry> = emptyList()

    var isOpen = false
        private set

    private class Cell(val root: LinearLayout, val icon: ImageView, val label: TextView) {
        var entry: AppEntry? = null
    }

    init {
        addView(mist, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        content.addView(
            grid,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        val buttonSize = (34 * density).toInt()
        content.addView(
            customizeButton,
            LinearLayout.LayoutParams(buttonSize, buttonSize).apply {
                topMargin = (10 * density).toInt()
                gravity = Gravity.CENTER_HORIZONTAL
            }
        )
        customizeButton.setOnClickListener { openPicker() }

        addView(
            content,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                val pad = (18 * density).toInt()
                // сетка смещена вниз: сверху тень шире, значки не должны её задевать
                setMargins(pad, pad + (26 * density).toInt(), pad, pad)
            }
        )
        visibility = GONE
        buildCells()
    }

    fun attach(repository: AppRepository) {
        this.repository = repository
        repository.load { groups ->
            allApps = groups.flatMap { it.apps }.sortedBy { it.label.lowercase() }
            loadSlots()
        }
    }

    private fun buildCells() {
        val iconSize = (34 * density).toInt()
        for (i in 0 until SLOTS) {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
            }
            val icon = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val label = TextView(context).apply {
                textSize = 9f
                setTextColor(Color.parseColor("#E8E2D4"))
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    (70 * density).toInt(),
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }
            box.addView(icon)
            box.addView(label)

            val params = GridLayout.LayoutParams().apply {
                // фиксированная ширина: GridLayout с wrap_content не измеряет
                // ячейки с weight, поэтому вес здесь не работает
                width = (74 * density).toInt()
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(i % COLUMNS)
                rowSpec = GridLayout.spec(i / COLUMNS)
                setMargins((4 * density).toInt(), (6 * density).toInt(), (4 * density).toInt(), (6 * density).toInt())
            }
            box.layoutParams = params
            grid.addView(box)

            val cell = Cell(box, icon, label)
            box.setOnClickListener { onCellClick(cell) }
            box.setOnLongClickListener {
                openPicker()
                true
            }
            cells.add(cell)
        }
    }

    private fun loadSlots() {
        val saved = prefs.getString(KEY_SELECTED, null)
        val chosen = if (saved.isNullOrEmpty()) {
            allApps.take(SLOTS)
        } else {
            saved.split("\n").mapNotNull { key -> allApps.firstOrNull { it.key() == key } }
        }
        for (i in 0 until SLOTS) bindCell(cells[i], chosen.getOrNull(i))
    }

    private fun AppEntry.key() = "$packageName/$activityName"

    private fun openPicker() {
        val repo = repository ?: return
        if (allApps.isEmpty()) return
        val current = cells.mapNotNull { it.entry }.map { it.key() }
        QuickGridPicker(context, allApps, repo, current, SLOTS) { chosen ->
            prefs.edit()
                .putString(KEY_SELECTED, chosen.joinToString("\n") { it.key() })
                .apply()
            for (i in 0 until SLOTS) bindCell(cells[i], chosen.getOrNull(i))
        }.show()
    }

    private fun bindCell(cell: Cell, entry: AppEntry?) {
        cell.entry = entry
        if (entry == null) {
            cell.icon.setImageDrawable(null)
            cell.label.text = "+"
            cell.label.alpha = 0.5f
            return
        }
        cell.label.alpha = 1f
        cell.label.text = entry.label
        cell.icon.setImageDrawable(null)
        repository?.requestIcon(entry) { bitmap ->
            if (cell.entry == entry) cell.icon.setImageBitmap(bitmap)
        }
    }

    private fun onCellClick(cell: Cell) {
        val entry = cell.entry
        if (entry == null) {
            openPicker()
            return
        }
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(android.content.ComponentName(entry.packageName, entry.activityName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            close()
        } catch (e: Exception) {
            // приложение удалили — очищаем ячейку
            bindCell(cell, null)
        }
    }

    // ------------------------------------------------------------- animation

    fun open() {
        if (isOpen) return
        isOpen = true
        grid.removeCallbacks(shrink)
        // Значки прячем ДО показа оверлея, иначе первый кадр рисует их полностью.
        for (cell in cells) {
            cell.root.alpha = 0f
            cell.root.scaleX = 0.8f
            cell.root.scaleY = 0.8f
        }
        content.alpha = 1f
        content.visibility = VISIBLE
        visibility = VISIBLE
        post { startOpening() }
    }

    private fun startOpening() {
        if (!isOpen) return
        val radius = min(width, height) * 0.47f
        mist.prepare(width / 2f, height / 2f, radius)
        mist.animateTo(1f, 460L, 0f)

        for ((index, cell) in cells.withIndex()) {
            cell.root.alpha = 0f
            cell.root.scaleX = 0.8f
            cell.root.scaleY = 0.8f
            cell.root.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(180L + index * 18L)
                .setDuration(240L)
                .start()
        }
        startMistTicker()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        grid.removeCallbacks(shrink)
        // Сначала полностью гаснет сетка, и только потом сжимается круг.
        content.animate()
            .alpha(0f)
            .setDuration(90L)
            .withEndAction {
                content.visibility = INVISIBLE
                content.alpha = 1f
                shrink.run()
            }
            .start()
    }

    private val shrink = Runnable {
        mist.animateTo(0f, 300L, 1f) {
            visibility = GONE
        }
    }

    /** Тап вне круга закрывает оверлей, внутри — работает сетка. */
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (!isOpen) return false
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val radius = min(width, height) * 0.47f
            val dx = event.x - width / 2f
            val dy = event.y - height / 2f
            if (dx * dx + dy * dy > radius * radius) {
                close()
            }
        }
        return true
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isOpen) return
            mist.tick()
            grid.postDelayed(this, 16L)
        }
    }

    private fun startMistTicker() {
        grid.removeCallbacks(ticker)
        grid.post(ticker)
    }

    companion object {
        private const val PREFS = "quick_grid"
        private const val KEY_SELECTED = "selected"
        private const val COLUMNS = 4
        private const val ROWS = 4
        private const val SLOTS = COLUMNS * ROWS
    }
}
