package com.evgenykon.blackhole

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Скачивание картинки или видео по ссылке (Pinterest / прямая ссылка на файл).
 *
 * Если ссылка ведёт сразу на файл (content-type image или video) —
 * сохраняем его. Если на HTML-страницу — ищем в разметке ссылку на видео
 * (og:video, video_url, .mp4) или картинку (og:image, i.pinimg.com) и тянем её.
 * Страницы Pinterest без авторизации отдают заглушку, поэтому для пинов
 * надёжнее прямая ссылка на файл.
 */
object PinterestImage {

    private const val TAG = "PinterestImage"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val MAX_PAGE_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 6
    private const val MIN_VIDEO_BYTES = 16 * 1024L

    private val io = Executors.newSingleThreadExecutor()

    data class Result(val file: File, val video: Boolean)

    interface Callback {
        fun onDone(result: Result?)
    }

    /** Колбэк приходит в рабочем потоке; вызывающий сам переключается на UI. */
    fun download(url: String, imageDest: File, videoDest: File, callback: Callback) {
        io.execute {
            val result = try {
                fetch(url.trim(), imageDest, videoDest)
            } catch (e: Exception) {
                Log.e(TAG, "download failed: ${e.message}")
                null
            }
            callback.onDone(result)
        }
    }

    private fun fetch(rawUrl: String, imageDest: File, videoDest: File): Result? {
        val url = when {
            rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
            rawUrl.startsWith("//") -> "https:$rawUrl"
            else -> "https://$rawUrl"
        }
        val conn = open(url, "text/html,application/xhtml+xml,image/*,video/*,*/*;q=0.8") ?: return null
        try {
            val contentType = conn.contentType.orEmpty().lowercase()
            if (contentType.startsWith("video/")) {
                val saved = save(conn.inputStream, videoDest) ?: return null
                return if (isPlayableVideo(saved)) {
                    Result(saved, true)
                } else {
                    saved.delete()
                    null
                }
            }
            if (contentType.startsWith("image/")) {
                val saved = save(conn.inputStream, imageDest) ?: return null
                if (!isImage(saved)) {
                    saved.delete()
                    return null
                }
                return Result(saved, false)
            }
            val html = readLimited(conn.inputStream)

            // Сначала видео: если на странице есть ссылка на ролик — берём его.
            val videoUrl = extractVideoUrl(html)
            if (videoUrl != null) {
                downloadMedia(unescape(videoUrl), videoDest)
                    ?.let { saved ->
                        if (isPlayableVideo(saved)) return Result(saved, true)
                        saved.delete()
                    }
            }

            val imageUrl = extractImageUrl(html) ?: return null
            val saved = downloadMedia(unescape(imageUrl), imageDest) ?: return null
            if (!isImage(saved)) {
                saved.delete()
                return null
            }
            return Result(saved, false)
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadMedia(url: String, dest: File): File? {
        val conn = open(url, "*/*") ?: return null
        try {
            return save(conn.inputStream, dest)
        } finally {
            conn.disconnect()
        }
    }

    private fun isImage(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private fun isPlayableVideo(file: File): Boolean {
        if (file.length() < MIN_VIDEO_BYTES) return false
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            hasVideo && duration > 0L
        } catch (e: Exception) {
            Log.w(TAG, "not a video: ${e.message}")
            false
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    /** GET с ручным проходом по редиректам (pin.it → pinterest.com/pin/...). */
    private fun open(url: String, accept: String): HttpURLConnection? {
        var current = url
        for (hop in 0..MAX_REDIRECTS) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", accept)
                setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location") ?: return null
                conn.disconnect()
                current = if (location.startsWith("http")) location else URL(URL(current), location).toString()
                continue
            }
            if (code !in 200..299) {
                Log.w(TAG, "http $code for $current")
                conn.disconnect()
                return null
            }
            return conn
        }
        return null
    }

    private fun readLimited(stream: java.io.InputStream): String {
        val bytes = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        stream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                val take = minOf(n, MAX_PAGE_BYTES - total)
                if (take > 0) bytes.write(buf, 0, take)
                total += n
                if (total >= MAX_PAGE_BYTES) break
            }
        }
        return bytes.toString("UTF-8")
    }

    private fun save(stream: java.io.InputStream, dest: File): File? {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        stream.use { input ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        }
        if (tmp.length() < 1024L) {
            tmp.delete()
            return null
        }
        if (dest.exists()) dest.delete()
        return if (tmp.renameTo(dest)) dest else {
            tmp.delete()
            null
        }
    }

    /** Достаёт ссылку на видео из HTML страницы, если она там есть. */
    fun extractVideoUrl(html: String): String? {
        val cleaned = html.replace(Regex("<style[\\s\\S]*?</style>"), "")
        val patterns = listOf(
            Regex("""https://v\.pinimg\.com/[A-Za-z0-9_./-]+\.mp4"""),
            Regex(""""video_url"\s*:\s*"([^"]+)""""),
            Regex(""""url"\s*:\s*"(https://[^"]+\.mp4[^"]*)""""),
            Regex("""<meta[^>]+property=["']og:video:secure_url["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+property=["']og:video["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:video["']""", RegexOption.IGNORE_CASE),
            Regex("""<source[^>]+src=["']([^"']+\.(?:mp4|webm|m4v)[^"']*)["']""", RegexOption.IGNORE_CASE),
            Regex("""https://[A-Za-z0-9_.~/%-]+\.(?:mp4|m4v)\b""")
        )
        for (pattern in patterns) {
            val match = pattern.find(unescape(cleaned)) ?: continue
            val candidate = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() } ?: match.value
            if (candidate.startsWith("http")) return unescape(candidate)
        }
        return null
    }

    /** Достаёт ссылку на картинку из HTML страницы. */
    fun extractImageUrl(html: String): String? {
        // 1. Прямая ссылка на картинку Pinterest (в т.ч. в JSON страницы).
        // Стили вырезаем: в них лежит фоновая картинка Pinterest, не пин.
        val cleaned = html.replace(Regex("<style[\\s\\S]*?</style>"), "")
        val pinimg = Regex(
            """https://i\.pinimg\.com/(?:originals|736x|564x|474x|236x)/[A-Za-z0-9_./-]+\.(?:jpg|jpeg|png|webp)"""
        ).find(unescape(cleaned))?.value
        if (pinimg != null) {
            // берём максимальное качество, оригинал у Pinterest обычно есть
            val original = pinimg.replaceFirst(Regex("""/(?:736x|564x|474x|236x)/"""), "/originals/")
            return original
        }
        // 2. og:image со страницы (но не общие заглушки Pinterest).
        val patterns = listOf(
            Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:image["']""", RegexOption.IGNORE_CASE),
            Regex(""""og:image"\s*:\s*"([^"]+)""""),
            Regex(""""og:image"\s*:\s*\{\s*"url"\s*:\s*"([^"]+)""""),
            Regex("""<meta[^>]+name=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val candidate = pattern.find(html)?.groupValues?.getOrNull(1)?.let { unescape(it) } ?: continue
            if (candidate.contains("s.pinimg.com/images/")) continue
            if (candidate.startsWith("http")) return candidate
        }
        return null
    }

    private fun unescape(value: String): String = value
        .replace("\\u002F", "/")
        .replace("\\/", "/")
        .replace("&amp;", "&")
        .replace("&#x2F;", "/")
        .replace("&#47;", "/")
}