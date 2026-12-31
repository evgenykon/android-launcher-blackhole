package com.evgenykon.blackhole

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Кадр-постер видео: сохраняется в JPEG и показывается на экране блокировки
 * вместо видео-фона.
 */
object VideoPoster {

    private const val TAG = "VideoPoster"
    private const val MAX_WIDTH = 1080

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun generate(context: Context, uri: Uri, dest: File, onReady: (() -> Unit)? = null) {
        val appContext = context.applicationContext
        io.execute {
            val ok = try {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(appContext, uri)
                    val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: retriever.getFrameAtTime()
                    if (frame != null) {
                        val scaled = if (frame.width > MAX_WIDTH) {
                            val h = (frame.height.toLong() * MAX_WIDTH / frame.width).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(frame, MAX_WIDTH, h, true)
                        } else {
                            frame
                        }
                        dest.parentFile?.mkdirs()
                        val tmp = File(dest.parentFile, dest.name + ".tmp")
                        FileOutputStream(tmp).use { out ->
                            scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
                        }
                        if (dest.exists()) dest.delete()
                        val ok = tmp.renameTo(dest)
                        if (!ok) tmp.delete()
                        ok
                    } else {
                        false
                    }
                } finally {
                    try {
                        retriever.release()
                    } catch (e: Exception) {
                        // ignore
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "poster failed: ${e.message}")
                false
            }
            if (ok) main.post { onReady?.invoke() }
        }
    }
}