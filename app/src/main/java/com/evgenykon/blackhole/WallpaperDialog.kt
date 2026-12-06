package com.evgenykon.blackhole

import android.app.Activity
import android.app.Dialog
import android.app.WallpaperManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Окно «Обои»: рендерит шейдер чёрной дыры в битмап и ставит его
 * на рабочий стол и/или экран блокировки.
 */
class WallpaperDialog(private val activity: Activity) {

    private data class Preset(
        val name: String,
        val time: Float,
        val tiltX: Float,
        val tiltY: Float,
        val flash: Float
    )

    private val presets = listOf(
        Preset("Спокойствие", 2.0f, 0f, 0f, 0f),
        Preset("Вихрь", 7.5f, 0.22f, 0.18f, 0f),
        Preset("Вспышка", 12.0f, -0.18f, 0.05f, 0.75f)
    )

    private var index = 0
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var dialog: Dialog? = null
    private var preview: ImageView? = null
    private var progress: TextView? = null
    private var presetViews: List<TextView> = emptyList()

    fun show() {
        val view = activity.layoutInflater.inflate(R.layout.dialog_wallpaper, null)
        val dlg = Dialog(activity)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setContentView(view)
        dlg.setCanceledOnTouchOutside(true)
        dlg.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setLayout(
                (activity.resources.displayMetrics.widthPixels * 0.9f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT
            )
        }
        dialog = dlg

        preview = view.findViewById(R.id.wallPreview)
        progress = view.findViewById(R.id.wallProgress)
        presetViews = listOf(
            view.findViewById(R.id.wallPreset0),
            view.findViewById(R.id.wallPreset1),
            view.findViewById(R.id.wallPreset2)
        )
        presetViews.forEachIndexed { i, textView ->
            textView.setOnClickListener {
                index = i
                highlight()
                renderPreview()
            }
        }
        highlight()

        view.findViewById<TextView>(R.id.wallHome).setOnClickListener { apply(WallpaperManager.FLAG_SYSTEM) }
        view.findViewById<TextView>(R.id.wallLock).setOnClickListener { apply(WallpaperManager.FLAG_LOCK) }
        view.findViewById<TextView>(R.id.wallBoth).setOnClickListener {
            apply(WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
        }
        view.findViewById<TextView>(R.id.wallCancel).setOnClickListener { dlg.dismiss() }

        dlg.setOnDismissListener { executor.shutdown() }
        dlg.show()
        renderPreview()
    }

    private fun highlight() {
        presetViews.forEachIndexed { i, textView ->
            textView.setTextColor(
                if (i == index) Color.parseColor("#FFC9A227") else Color.parseColor("#FF8C8778")
            )
        }
    }

    /** Превью в половинном разрешении — быстро и достаточно для выбора. */
    private fun renderPreview() {
        val preset = presets[index]
        progress?.text = "рендер…"
        progress?.visibility = View.VISIBLE
        val width = 480
        val height = (width * activity.resources.displayMetrics.heightPixels /
                activity.resources.displayMetrics.widthPixels.toFloat()).toInt()
        executor.execute {
            val bitmap = WallpaperRenderer.render(width, height, preset.time, preset.tiltX, preset.tiltY, preset.flash, DIM)
            main.post {
                if (bitmap != null) {
                    preview?.setImageBitmap(bitmap)
                    progress?.visibility = View.GONE
                } else {
                    progress?.text = "ошибка рендера"
                }
            }
        }
    }

    /** Полное разрешение экрана и установка обоев. */
    private fun apply(flags: Int) {
        val preset = presets[index]
        val metrics = activity.resources.displayMetrics
        progress?.text = "установка…"
        progress?.visibility = View.VISIBLE
        executor.execute {
            val bitmap = WallpaperRenderer.render(
                metrics.widthPixels, metrics.heightPixels,
                preset.time, preset.tiltX, preset.tiltY, preset.flash, DIM
            )
            main.post {
                if (bitmap == null) {
                    progress?.text = "ошибка рендера"
                    return@post
                }
                try {
                    val manager = WallpaperManager.getInstance(activity)
                    // crop hint = весь кадр, иначе система приближает картинку для параллакса
                    val visible = Rect(0, 0, bitmap.width, bitmap.height)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        manager.setBitmap(bitmap, visible, true, flags)
                    } else {
                        manager.setBitmap(bitmap, visible, true, 0)
                    }
                    Toast.makeText(activity, "Обои установлены", Toast.LENGTH_SHORT).show()
                    dialog?.dismiss()
                } catch (e: Exception) {
                    progress?.text = "не удалось: ${e.message}"
                }
            }
        }
    }

    companion object {
        /** Обои затемняются, чтобы значки и текст читались. */
        private const val DIM = 0.72f
    }
}
