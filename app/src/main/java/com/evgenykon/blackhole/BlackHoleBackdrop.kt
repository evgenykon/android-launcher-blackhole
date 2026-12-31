package com.evgenykon.blackhole

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.ImageView
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Статичный фон с чёрной дырой.
 *
 * Шейдер рендерится ровно один раз (оффскрин, полное разрешение экрана) и
 * кешируется в PNG в filesDir; дальше на главный экран и экран блокировки
 * ставится обычный ImageView. Никакой анимации, сенсоров и GLSurfaceView.
 */
object BlackHoleBackdrop {

    private const val TAG = "BlackHoleBackdrop"
    /** Кадр «спокойного» диска: без наклона и вспышки. */
    private const val RENDER_TIME = 2.0f
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var cached: Bitmap? = null
    @Volatile private var pending: Bitmap? = null

    fun apply(view: ImageView) {
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        cached?.let {
            view.setImageBitmap(it)
            return
        }
        pending?.let {
            view.setImageBitmap(it)
            return
        }
        val metrics = view.context.resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        if (width <= 0 || height <= 0) return
        val appContext = view.context.applicationContext
        io.execute {
            val bitmap = loadOrRender(appContext, width, height)
            main.post {
                if (bitmap != null) {
                    cached = bitmap
                    view.setImageBitmap(bitmap)
                } else {
                    Log.e(TAG, "backdrop unavailable")
                }
            }
        }
    }

    private fun loadOrRender(context: Context, width: Int, height: Int): Bitmap? {
        cached?.let { return it }
        pending?.let { return it }
        val file = File(context.filesDir, "blackhole_static_${width}x${height}.png")
        if (file.exists()) {
            val decoded = BitmapFactory.decodeFile(file.absolutePath)
            if (decoded != null) return decoded
            file.delete()
        }
        // Промежуточный битмап сразу кладём в pending, чтобы экран блокировки
        // не запустил второй параллельный рендер.
        val bitmap = WallpaperRenderer.render(
            width, height, RENDER_TIME, 0f, 0f, 0f, 1.0f
        ) ?: return null
        pending = bitmap
        try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } catch (e: Exception) {
            Log.e(TAG, "cache write failed: ${e.message}")
        }
        return bitmap
    }
}