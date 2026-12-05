package com.evgenykon.blackhole

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors

data class AppEntry(
    val packageName: String,
    val activityName: String,
    val label: String,
    val category: Int
)

data class AppGroup(val title: String, val apps: List<AppEntry>)

/**
 * Единственный источник данных лончера: список activity с CATEGORY_LAUNCHER,
 * группировка по ApplicationInfo.category и ленивая загрузка иконок в 2 потока.
 * Никаких сервисов, БД и фоновых задач — данные читаются при каждом показе.
 */
class AppRepository(private val context: Context) {

    private val pm: PackageManager = context.packageManager
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)

    private val density = context.resources.displayMetrics.density
    private val iconPx = (52 * density).toInt().coerceAtLeast(48)

    private val iconCache = object : LruCache<String, Bitmap>(iconCacheKb()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val namedGroups: List<Pair<Int, String>> = listOf(
        ApplicationInfo.CATEGORY_GAME to "Игры",
        ApplicationInfo.CATEGORY_SOCIAL to "Соцсети",
        ApplicationInfo.CATEGORY_PRODUCTIVITY to "Работа",
        ApplicationInfo.CATEGORY_NEWS to "Новости",
        ApplicationInfo.CATEGORY_AUDIO to "Аудио",
        ApplicationInfo.CATEGORY_VIDEO to "Видео",
        ApplicationInfo.CATEGORY_IMAGE to "Фото",
        ApplicationInfo.CATEGORY_MAPS to "Карты",
        ApplicationInfo.CATEGORY_ACCESSIBILITY to "Доступность"
    )

    fun load(callback: (List<AppGroup>) -> Unit) {
        executor.execute {
            val groups = queryGroups()
            main.post { callback(groups) }
        }
    }

    private fun queryGroups(): List<AppGroup> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = try {
            pm.queryIntentActivities(intent, 0)
        } catch (e: Exception) {
            emptyList()
        }

        val collator = Collator.getInstance(Locale("ru"))
        val buckets = HashMap<Int, MutableList<AppEntry>>()
        val seen = HashSet<String>()

        for (info in resolved) {
            val activityInfo = info.activityInfo ?: continue
            val pkg = activityInfo.packageName ?: continue
            if (pkg == context.packageName) continue

            val key = "$pkg/${activityInfo.name}"
            if (!seen.add(key)) continue

            val label = (info.loadLabel(pm)?.toString() ?: pkg).trim().ifEmpty { pkg }
            val category = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activityInfo.applicationInfo?.category ?: ApplicationInfo.CATEGORY_UNDEFINED
            } else {
                ApplicationInfo.CATEGORY_UNDEFINED
            }
            buckets.getOrPut(category) { ArrayList() }
                .add(AppEntry(pkg, activityInfo.name, label, category))
        }

        val result = ArrayList<AppGroup>(namedGroups.size + 1)
        val used = HashSet<Int>()
        for (pair in namedGroups) {
            val category = pair.first
            val title = pair.second
            val apps = buckets[category] ?: continue
            if (apps.isEmpty()) continue
            used.add(category)
            apps.sortWith { a, b -> collator.compare(a.label, b.label) }
            result.add(AppGroup(title, apps))
        }

        // Всё, что не попало в известные категории (в том числе CATEGORY_UNDEFINED,
        // куда Android относит большинство приложений), — в общую группу.
        val rest = ArrayList<AppEntry>()
        for (entry in buckets.entries) {
            if (used.contains(entry.key)) continue
            rest.addAll(entry.value)
        }
        if (rest.isNotEmpty()) {
            rest.sortWith { a, b -> collator.compare(a.label, b.label) }
            result.add(AppGroup("Приложения", rest))
        }
        return result
    }

    fun requestIcon(entry: AppEntry, onLoaded: (Bitmap) -> Unit) {
        val key = entry.packageName + "/" + entry.activityName
        val cached = iconCache.get(key)
        if (cached != null) {
            onLoaded(cached)
            return
        }
        executor.execute {
            val bitmap = renderIcon(entry) ?: return@execute
            iconCache.put(key, bitmap)
            main.post { onLoaded(bitmap) }
        }
    }

    private fun renderIcon(entry: AppEntry): Bitmap? {
        return try {
            val component = android.content.ComponentName(entry.packageName, entry.activityName)
            val drawable = pm.getActivityIcon(component)
            val bmp = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, iconPx, iconPx)
            drawable.draw(canvas)
            bmp
        } catch (e: Exception) {
            null
        }
    }

    private fun iconCacheKb(): Int {
        val max = Runtime.getRuntime().maxMemory() / 1024
        return (max / 16).toInt().coerceIn(4 * 1024, 24 * 1024)
    }
}
