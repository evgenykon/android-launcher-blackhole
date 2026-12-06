package com.evgenykon.blackhole

import android.content.Context
import android.content.pm.ApplicationInfo

/**
 * Группы приложений: «Без категории» + встроенные + пользовательские.
 * Хранится в SharedPreferences обычным текстом (без JSON-библиотек).
 */
class GroupStore(context: Context) {

    private val prefs = context.getSharedPreferences("groups", Context.MODE_PRIVATE)
    private val userGroups = ArrayList<String>()
    private val hiddenGroups = HashSet<String>()
    private val assignments = HashMap<String, String>()

    init {
        prefs.getString(KEY_GROUPS, "").orEmpty()
            .split("\n").filter { it.isNotBlank() }
            .forEach { userGroups.add(it) }
        prefs.getString(KEY_HIDDEN, "").orEmpty()
            .split("\n").filter { it.isNotBlank() }
            .forEach { hiddenGroups.add(it) }
        prefs.getString(KEY_ASSIGN, "").orEmpty()
            .split("\n").filter { it.contains("\t") }
            .forEach { line ->
                val parts = line.split("\t")
                if (parts.size == 2) assignments[parts[0]] = parts[1]
            }
    }

    /** «Без категории» всегда первая — в ней всё, что не разложено вручную. */
    fun groupNames(): List<String> {
        val collator = java.text.Collator.getInstance(java.util.Locale("ru"))
        val rest = (DEFAULT_GROUPS.filter { it !in hiddenGroups } + userGroups)
            .distinct()
            .sortedWith { a, b -> collator.compare(a, b) }
        return listOf(FALLBACK) + rest
    }

    fun groupOf(key: String): String? = assignments[key]

    fun assign(key: String, group: String) {
        if (group == FALLBACK) assignments.remove(key) else assignments[key] = group
        saveAssignments()
    }

    fun addGroup(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        if (groupNames().any { it.equals(trimmed, ignoreCase = true) }) return false
        userGroups.add(trimmed)
        userGroups.sortWith { a, b -> a.compareTo(b, ignoreCase = true) }
        prefs.edit().putString(KEY_GROUPS, userGroups.joinToString("\n")).apply()
        return true
    }

    /** Удаление категории: приложения из неё возвращаются в «Без категории». */
    fun deleteGroup(name: String) {
        if (name == FALLBACK) return
        if (userGroups.remove(name)) {
            prefs.edit().putString(KEY_GROUPS, userGroups.joinToString("\n")).apply()
        } else {
            hiddenGroups.add(name)
            prefs.edit().putString(KEY_HIDDEN, hiddenGroups.joinToString("\n")).apply()
        }
        val stale = assignments.filterValues { it == name }.keys.toList()
        stale.forEach { assignments.remove(it) }
        saveAssignments()
    }

    fun userGroupNames(): List<String> = userGroups.toList()

    private fun saveAssignments() {
        val text = assignments.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        prefs.edit().putString(KEY_ASSIGN, text).apply()
    }

    companion object {
        const val FALLBACK = "Без категории"

        private const val KEY_GROUPS = "user_groups"
        private const val KEY_HIDDEN = "hidden_groups"
        private const val KEY_ASSIGN = "assignments"

        private val DEFAULT_GROUPS = listOf(
            "Игры", "Соцсети", "Работа", "Новости", "Аудио", "Видео", "Фото", "Карты", "Доступность"
        )

        /** Группа по категории из манифеста. */
        fun groupForCategory(category: Int): String = when (category) {
            ApplicationInfo.CATEGORY_GAME -> "Игры"
            ApplicationInfo.CATEGORY_SOCIAL -> "Соцсети"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Работа"
            ApplicationInfo.CATEGORY_NEWS -> "Новости"
            ApplicationInfo.CATEGORY_AUDIO -> "Аудио"
            ApplicationInfo.CATEGORY_VIDEO -> "Видео"
            ApplicationInfo.CATEGORY_IMAGE -> "Фото"
            ApplicationInfo.CATEGORY_MAPS -> "Карты"
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> "Доступность"
            else -> FALLBACK
        }
    }
}
