package com.evgenykon.blackhole

import android.content.Context
import android.net.Uri

/**
 * Выбранный фон лончера: стандартная чёрная дыра, картинка или видео.
 * Хранится в SharedPreferences; картинка/видео — как URI (галерея с
 * persistable-разрешением или файл в filesDir, скачанный из Pinterest).
 */
object BackgroundStore {

    private const val PREFS = "launcher"
    private const val KEY_TYPE = "bg_type"
    private const val KEY_SOURCE = "bg_source"

    const val TYPE_DEFAULT = "default"
    const val TYPE_IMAGE = "image"
    const val TYPE_VIDEO = "video"

    data class State(val type: String, val source: String?)

    fun read(context: Context): State {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return State(
            prefs.getString(KEY_TYPE, TYPE_DEFAULT) ?: TYPE_DEFAULT,
            prefs.getString(KEY_SOURCE, null)
        )
    }

    fun setDefault(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TYPE, TYPE_DEFAULT)
            .remove(KEY_SOURCE)
            .apply()
    }

    fun setImage(context: Context, uri: Uri) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TYPE, TYPE_IMAGE)
            .putString(KEY_SOURCE, uri.toString())
            .apply()
    }

    fun setVideo(context: Context, uri: Uri) {
        // Старый постер больше не актуален: экран блокировки не должен
        // показывать кадр от предыдущего видео.
        posterFile(context).delete()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TYPE, TYPE_VIDEO)
            .putString(KEY_SOURCE, uri.toString())
            .apply()
    }

    /** Файл, куда сохраняется картинка, скачанная по ссылке. */
    fun pinterestFile(context: Context) = java.io.File(context.filesDir, "pinterest_background.img")

    /** Файл, куда сохраняется видео, скачанное по ссылке. */
    fun pinterestVideoFile(context: Context) = java.io.File(context.filesDir, "pinterest_background_video.mp4")

    /** Кадр-постер текущего видео-фона — показывается на экране блокировки. */
    fun posterFile(context: Context) = java.io.File(context.filesDir, "background_poster.jpg")
}