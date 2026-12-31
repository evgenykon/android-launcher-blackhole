package com.evgenykon.blackhole

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Окно «Фон»: выбор фона лончера — стандартная чёрная дыра, картинка или
 * видео из галереи, либо картинка по ссылке Pinterest.
 */
class BackgroundDialog(
    private val activity: Activity,
    private val onPickImage: () -> Unit,
    private val onPickVideo: () -> Unit,
    private val onPinterest: (String) -> Unit
) {

    private var dialog: Dialog? = null
    private var preview: ImageView? = null
    private var status: TextView? = null
    private var link: EditText? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var token = 0

    fun show() {
        val view = activity.layoutInflater.inflate(R.layout.dialog_background, null)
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
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog = dlg

        preview = view.findViewById(R.id.bgPreview)
        status = view.findViewById(R.id.bgStatus)
        link = view.findViewById(R.id.bgLink)

        view.findViewById<View>(R.id.bgPickImage).setOnClickListener {
            onPickImage()
        }
        view.findViewById<View>(R.id.bgPickVideo).setOnClickListener {
            onPickVideo()
        }
        view.findViewById<View>(R.id.bgReset).setOnClickListener {
            BackgroundStore.setDefault(activity)
            refresh()
        }
        view.findViewById<View>(R.id.bgPinterest).setOnClickListener {
            val url = link?.text?.toString()?.trim().orEmpty()
            if (url.isEmpty()) {
                status?.text = "Вставьте ссылку на пин"
                status?.visibility = View.VISIBLE
            } else {
                setStatus("загружаю…")
                onPinterest(url)
            }
        }
        view.findViewById<View>(R.id.bgClose).setOnClickListener { dlg.dismiss() }
        dlg.setOnDismissListener { io.shutdown() }
        dlg.show()
        refresh()
    }

    fun isShowing(): Boolean = dialog?.isShowing == true

    fun setStatus(text: String) {
        main.post {
            status?.text = text
            status?.visibility = View.VISIBLE
        }
    }

    /** Показать текущий выбор фона в превью. */
    fun refresh() {
        val preview = preview ?: return
        if (io.isShutdown) return
        val state = BackgroundStore.read(activity)
        token++
        val current = token
        when {
            state.type == BackgroundStore.TYPE_VIDEO && state.source != null -> {
                preview.setImageDrawable(null)
                status?.text = "Видео · зациклено, без звука"
                status?.visibility = View.VISIBLE
            }
            state.type == BackgroundStore.TYPE_IMAGE && state.source != null -> {
                setStatus("загрузка…")
                val context = activity.applicationContext
                val uri = Uri.parse(state.source)
                io.execute {
                    val bitmap = decode(context, uri)
                    main.post {
                        if (current != token) return@post
                        if (bitmap != null) {
                            preview.setImageBitmap(bitmap)
                            status?.visibility = View.GONE
                        } else {
                            preview.setImageDrawable(null)
                            status?.text = "не удалось открыть картинку"
                            status?.visibility = View.VISIBLE
                        }
                    }
                }
            }
            else -> {
                BlackHoleBackdrop.apply(preview)
                status?.visibility = View.GONE
            }
        }
    }

    private fun decode(context: Context, uri: Uri) = try {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth > 0 && bounds.outWidth / (sample * 2) >= 960) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (e: Exception) {
        null
    }
}