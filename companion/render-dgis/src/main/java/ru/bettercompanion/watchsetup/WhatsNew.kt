package ru.bettercompanion.watchsetup

import android.content.Context

/**
 * «Что нового» после обновления патча: разделы CHANGELOG.md (вшиты при сборке, [ChangelogData]) новее версии,
 * которую пользователь уже видел. Показ — уведомлением из [WatchSetup] и разделом на [WatchSetupActivity].
 */
object WhatsNew {
    class Entry(val version: String, val date: String, val text: String)

    private const val SEEN = "seenVersion"

    val all: List<Entry> = ChangelogData.ENTRIES.map { Entry(it[0], it[1], it[2]) }
    val current: Entry? get() = all.firstOrNull()

    /** Разделы, которые ещё не показывали. Пусто — при первой установке патча и если версия не менялась. */
    fun pending(ctx: Context): List<Entry> {
        val cur = current ?: return emptyList()
        val prefs = ctx.getSharedPreferences("tgwl", Context.MODE_PRIVATE)
        val seen = prefs.getString(SEEN, null)
            // Версии до 0.3.7 версию не запоминали: следы их работы → это обновление, показываем текущий раздел
            ?: return if (prefs.contains("notified") || prefs.contains("installed")) listOf(cur) else { markSeen(ctx); emptyList() }
        return all.filter { newer(it.version, seen) }
    }

    fun markSeen(ctx: Context) {
        val cur = current ?: return
        ctx.getSharedPreferences("tgwl", Context.MODE_PRIVATE).edit().putString(SEEN, cur.version).apply()
    }

    /** Текст для уведомления: при нескольких версиях — с заголовками версий. */
    fun format(entries: List<Entry>): String =
        if (entries.size == 1) entries[0].text
        else entries.joinToString("\n\n") { "${it.version}\n${it.text}" }

    private fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}
