package com.evgenykon.blackhole

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Автообновление с GitHub Releases: проверяет latest-релиз, сравнивает версии,
 * качает APK и открывает системный установщик.
 */
object Updater {

    private const val API =
        "https://api.github.com/repos/evgenykon/android-launcher-blackhole/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_LAST = "last_check"
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    private class Release(
        val version: String,
        val url: String,
        val notes: String,
        val size: Long
    )

    fun check(activity: Activity, silent: Boolean) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (silent && now - prefs.getLong(KEY_LAST, 0) < CHECK_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST, now).apply()

        Thread {
            val release = try {
                fetch()
            } catch (e: Exception) {
                null
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                when {
                    release == null ->
                        if (!silent) toast(activity, "Не удалось проверить обновления")
                    isNewer(release.version, BuildConfig.VERSION_NAME) ->
                        showDialog(activity, release)
                    !silent ->
                        toast(activity, "Установлена последняя версия ${BuildConfig.VERSION_NAME}")
                }
            }
        }.start()
    }

    private fun fetch(): Release? {
        val connection = URL(API).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "BlackHoleLauncher")
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        connection.disconnect()

        val json = JSONObject(body)
        val tag = json.optString("tag_name").removePrefix("v")
        val notes = json.optString("body").take(700)
        val assets = json.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                return Release(
                    tag,
                    asset.optString("browser_download_url"),
                    notes,
                    asset.optLong("size")
                )
            }
        }
        return null
    }

    /** Сравнение версий по числам: 1.3.0 > 1.2.9. */
    fun isNewer(remote: String, local: String): Boolean {
        val remoteParts = remote.removePrefix("v").substringBefore("-").split(".")
            .mapNotNull { it.toIntOrNull() }
        val localParts = local.removePrefix("v").substringBefore("-").split(".")
            .mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(remoteParts.size, localParts.size)) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun showDialog(activity: Activity, release: Release) {
        val sizeMb = if (release.size > 0) String.format("%.1f МБ", release.size / 1048576f) else ""
        val notes = release.notes.lines().filter { it.isNotBlank() }.take(12).joinToString("\n")
        AlertDialog.Builder(activity)
            .setTitle("Обновление ${release.version}")
            .setMessage(listOf(notes, sizeMb).filter { it.isNotBlank() }.joinToString("\n\n"))
            .setPositiveButton("Обновить") { _, _ -> download(activity, release) }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun download(activity: Activity, release: Release) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            toast(activity, "Разрешите установку из этого источника")
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.packageName)
            )
            try {
                activity.startActivity(intent)
            } catch (e: Exception) {
                activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }
            return
        }

        val progress = ProgressDialog(activity).apply {
            setMessage("Загрузка обновления…")
            setCancelable(false)
            show()
        }
        Thread {
            val dir = activity.getExternalFilesDir(null) ?: activity.cacheDir
            val file = File(dir, "update.apk")
            try {
                URL(release.url).openStream().use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                activity.runOnUiThread {
                    progress.dismiss()
                    install(activity, file)
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    progress.dismiss()
                    toast(activity, "Не удалось скачать обновление")
                }
            }
        }.start()
    }

    private fun install(activity: Activity, file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                activity,
                activity.packageName + ".files",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
        } catch (e: Exception) {
            toast(activity, "Установщик недоступен")
        }
    }

    private fun toast(activity: Activity, text: String) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
    }
}
