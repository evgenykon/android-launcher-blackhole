package com.evgenykon.blackhole

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Скачивание картинки по ссылке Pinterest (обычная ссылка на пин или
 * короткая pin.it). Страница пина содержит прямую ссылку на картинку в
 * meta og:image; её и тянем. Если ссылка ведёт сразу на картинку — сохраняем
 * её как есть.
 */
object PinterestImage {

    private const val TAG = "PinterestImage"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val MAX_PAGE_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 6

    private val io = Executors.newSingleThreadExecutor()

    interface Callback {
        fun onDone(file: File?)
    }

    /** Колбэк приходит в рабочем потоке; вызывающий сам переключается на UI. */
    fun download(url: String, dest: File, callback: Callback) {
        io.execute {
            val file = try {
                fetch(url.trim(), dest)
            } catch (e: Exception) {
                Log.e(TAG, "download failed: ${e.message}")
                null
            }
            callback.onDone(file)
        }
    }

    private fun fetch(rawUrl: String, dest: File): File? {
        val url = when {
            rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
            rawUrl.startsWith("//") -> "https:$rawUrl"
            else -> "https://$rawUrl"
        }
        val conn = open(url, "text/html,application/xhtml+xml,image/*,*/*;q=0.8") ?: return null
        try {
            val contentType = conn.contentType.orEmpty().lowercase()
            if (contentType.startsWith("image/")) {
                return save(conn.inputStream, dest)
            }
            val html = readLimited(conn.inputStream)
            val imageUrl = extractImageUrl(html) ?: return null
            val imageConn = open(unescape(imageUrl), "image/*,*/*;q=0.8") ?: return null
            val saved = save(imageConn.inputStream, dest) ?: return null
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(saved.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                saved.delete()
                return null
            }
            return saved
        } finally {
            conn.disconnect()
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