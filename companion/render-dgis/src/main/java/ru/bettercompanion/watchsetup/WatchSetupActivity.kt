package ru.bettercompanion.watchsetup

import android.app.Activity
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Экран «To GIS with love на часах» внутри пропатченного 2GIS (процесс :bcrender).
 * Установка: ADB через Wi‑Fi (сопряжение по коду, который показывают часы). Обновление: по Bluetooth (Data Layer).
 */
class WatchSetupActivity : Activity() {
    /** Только опрос часов; отправка и установка — в [Jobs], они переживают экран. */
    private val io = Executors.newSingleThreadExecutor()

    /**
     * Отправка по Bluetooth и установка по ADB живут в процессе, а не в экране: экран можно закрыть и открыть снова
     * (по уведомлению, после поворота на прошивках, которые всё же пересоздают окно) — он покажет ход работы,
     * а запустить её второй раз не даст.
     */
    private object Jobs {
        val worker = Executors.newSingleThreadExecutor()
        @Volatile var btBusy = false
        @Volatile var btText: String? = null
        @Volatile var adbBusy = false
        val adbLog = StringBuilder()
        /** Открытый экран (главный поток). */
        var ui: WatchSetupActivity? = null
    }
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var updateCard: LinearLayout
    private lateinit var updateInfo: TextView
    private lateinit var updateBtn: Button
    private lateinit var btLog: TextView
    private lateinit var wifiBox: LinearLayout
    private lateinit var wifiToggle: TextView
    private var wifiExpanded = false
    private lateinit var pairAddr: EditText
    private lateinit var pairCode: EditText
    private lateinit var connAddr: EditText
    private lateinit var installBtn: Button
    private var outdated: WatchSetup.Watch? = null

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = "To GIS with love на часах"
        // Edge-to-edge на всех версиях (на Android 15+ оно и так принудительное): вёрстка одна, отступы — по insets
        window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION") run { window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT }
        WatchSetup.cancelNotification(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(16f), dp(20f), dp(24f)) }
        fun text(s: String, size: Float = 15f, bold: Boolean = false, color: Int = Color.rgb(0x22, 0x22, 0x22), parent: ViewGroup = col) =
            TextView(this).apply {
                text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(6f), 0, dp(6f))
            }.also { parent.addView(it) }
        fun field(hint: String, type: Int, parent: ViewGroup) = EditText(this).apply { this.hint = hint; inputType = type; isSingleLine = true }.also { parent.addView(it) }
        fun rounded(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != null) setStroke(dp(1f), stroke)
        }

        val bundled = WatchSetup.bundled(this)
        // Своя шапка вместо ActionBar: 2GIS собран под targetSdk 35+, на Android 15+ окно всегда edge-to-edge,
        // и системная шапка с панелью состояния ложились поверх содержимого
        text("To GIS with love на часах", 22f, bold = true).setPadding(0, dp(8f), 0, dp(2f))
        text("Версия ${bundled?.versionName ?: ""}", 14f, color = Color.GRAY).setPadding(0, 0, 0, dp(6f))
        status = text("Ищу часы…", color = Color.DKGRAY)

        // Основной путь — обновление по Bluetooth: заметная карточка сверху, прогресс показывается прямо в ней.
        updateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = rounded(Color.rgb(0xEA, 0xF7, 0xEE), 16f, Color.rgb(0xB5, 0xE3, 0xC3))
            setPadding(dp(16f), dp(12f), dp(16f), dp(14f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) }
        }
        col.addView(updateCard)
        text("Доступно обновление", 18f, bold = true, parent = updateCard)
        updateInfo = text("", 15f, color = Color.rgb(0x33, 0x33, 0x33), parent = updateCard)
        updateBtn = Button(this).apply {
            text = "Обновить по Bluetooth"; textSize = 17f; setTextColor(Color.WHITE); isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD; stateListAnimator = null; minHeight = dp(56f)
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(0x40, 0, 0, 0)), rounded(ACCENT, 28f), null)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) }
            setOnClickListener { updateOverBluetooth() }
        }
        updateCard.addView(updateBtn)
        btLog = text("", 14f, color = Color.rgb(0x33, 0x33, 0x33), parent = updateCard).apply { visibility = View.GONE }

        // Что нового: последняя версия раскрыта, остальные — под ссылкой
        WhatsNew.current?.let { cur ->
            val news = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(Color.rgb(0xF4, 0xF5, 0xF7), 16f)
                setPadding(dp(16f), dp(10f), dp(16f), dp(12f))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) }
            }
            col.addView(news)
            text("Что нового в ${cur.version}", 17f, bold = true, parent = news)
            text(cur.text, 14f, color = Color.rgb(0x33, 0x33, 0x33), parent = news)
            val older = WhatsNew.all.drop(1)
            if (older.isNotEmpty()) {
                val box = TextView(this).apply {
                    text = older.joinToString("\n\n") { "${it.version} — ${it.date}\n${it.text}" }
                    textSize = 14f; setTextColor(Color.rgb(0x55, 0x55, 0x55)); visibility = View.GONE
                    setPadding(0, dp(6f), 0, dp(6f))
                }
                text("Предыдущие версии ›", 15f, color = ACCENT, parent = news).apply {
                    setPadding(0, dp(10f), 0, dp(4f))
                    setOnClickListener { box.visibility = View.VISIBLE; visibility = View.GONE }
                }
                news.addView(box)
            }
        }

        // Установка по Wi‑Fi — для первой установки; при доступном обновлении свёрнута под ссылкой.
        wifiToggle = text("Не получается? Установить по Wi‑Fi ›", 15f, color = ACCENT).apply {
            visibility = View.GONE; setPadding(0, dp(14f), 0, dp(14f))
            setOnClickListener { wifiExpanded = true; applyVisibility() }
        }
        wifiBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(wifiBox)
        text("Установка по Wi‑Fi", 17f, bold = true, parent = wifiBox).setPadding(0, dp(18f), 0, dp(4f))
        text("1. На часах: Настройки → Система → Об устройстве → Версии ПО → 7 раз нажмите «Номер сборки».\n" +
             "2. Настройки → Параметры разработчика: включите «Отладка по ADB» и «Отладка по Wi‑Fi». Часы и телефон должны быть в одной сети Wi‑Fi.\n" +
             "3. «Отладка по Wi‑Fi» → «Подключить новое устройство»: часы покажут код и адрес. Введите их ниже.\n" +
             "Если на часах стоит компаньон 2GIS, он будет заменён.", 14f, parent = wifiBox)
        pairAddr = field("Адрес сопряжения (IP:порт)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, wifiBox)
        pairCode = field("Код сопряжения (6 цифр)", InputType.TYPE_CLASS_NUMBER, wifiBox)
        connAddr = field("Адрес подключения (если не найдётся сам)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, wifiBox)
        installBtn = Button(this).apply { text = "Установить на часы"; setOnClickListener { installOverAdb() } }
        wifiBox.addView(installBtn)
        text("После установки «Отладку по Wi‑Fi» на часах можно выключить.", 13f, color = Color.GRAY, parent = wifiBox)
        logView = text("", 13f, color = Color.rgb(0x44, 0x44, 0x44), parent = wifiBox).apply { typeface = Typeface.MONOSPACE }

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.WHITE); addView(col); clipToPadding = false }
        // Отступы под панель состояния, навигацию, вырез и клавиатуру (adjustResize при edge-to-edge не работает)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val t = android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.ime()
            val i = insets.getInsets(t)
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        setContentView(scroll)
        // Тёмные значки на белом фоне; insetsController есть только после setContentView (до него — NPE)
        val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(light, light)
        Jobs.ui = this
        showJobs()
        refresh()
    }

    override fun onDestroy() { if (Jobs.ui === this) Jobs.ui = null; io.shutdownNow(); super.onDestroy() }

    /** Состояние фоновых работ → на экран (после открытия и при каждом изменении). */
    private fun showJobs() {
        Jobs.btText?.let { btLog.text = it; btLog.visibility = View.VISIBLE }
        updateBtn.isEnabled = !Jobs.btBusy; updateBtn.alpha = if (Jobs.btBusy) 0.5f else 1f
        synchronized(Jobs.adbLog) { logView.text = Jobs.adbLog.toString() }
        installBtn.isEnabled = !Jobs.adbBusy
        if (Jobs.adbBusy || Jobs.adbLog.isNotEmpty()) wifiExpanded = true
        if (::updateCard.isInitialized) applyVisibility()
    }

    private fun postJobs() = android.os.Handler(android.os.Looper.getMainLooper()).post { Jobs.ui?.showJobs() }

    private fun log(s: String) {
        synchronized(Jobs.adbLog) { Jobs.adbLog.append(if (Jobs.adbLog.isEmpty()) "" else "\n").append(s) }
        postJobs()
    }

    private fun btStatus(s: String) { Jobs.btText = s; postJobs() }

    private fun applyVisibility() {
        val hasUpdate = outdated != null
        updateCard.visibility = if (hasUpdate) View.VISIBLE else View.GONE
        wifiToggle.visibility = if (hasUpdate && !wifiExpanded) View.VISIBLE else View.GONE
        wifiBox.visibility = if (!hasUpdate || wifiExpanded) View.VISIBLE else View.GONE
    }

    private fun refresh() = io.execute {
        val b = WatchSetup.bundled(this)
        val ws = try { WatchSetup.watches(this) } catch (e: Exception) { emptyList() }
        val lines = if (ws.isEmpty()) "Часы не подключены к телефону. Для установки по Wi‑Fi это не обязательно." else ws.joinToString("\n") { w ->
            "«${w.name}»: " + when {
                w.version == null -> "приложение не установлено"
                b != null && w.version < b.versionCode -> "версия ${w.version}, доступна ${b.versionCode}"
                else -> "установлена актуальная версия"
            }
        }
        val o = ws.firstOrNull { b != null && it.version != null && it.version < b.versionCode }
        runOnUiThread {
            outdated = o
            status.text = lines
            status.visibility = if (o != null && ws.size == 1) View.GONE else View.VISIBLE
            if (o != null) updateInfo.text = "На «${o.name}» сборка ${o.version}, доступна ${b?.versionName} (${b?.versionCode})"
            applyVisibility()
        }
    }

    private fun updateOverBluetooth() {
        val w = outdated ?: return
        if (Jobs.btBusy) return
        Jobs.btBusy = true
        btStatus("Отправляю приложение на «${w.name}»… Это может занять пару минут.")
        val app = applicationContext
        Jobs.worker.execute {
            var err: String? = null
            val ok = try { WatchSetup.sendOverDataLayer(app, w.id) } catch (e: Exception) { err = e.message; false }
            Jobs.btBusy = false
            btStatus(if (ok) "Отправлено. На часах: если попросят, включите «Установка неизвестных приложений», затем нажмите «Обновить»."
                     else "Не удалось отправить${err?.let { ": $it" } ?: ""}. Попробуйте ещё раз или установите по Wi‑Fi.")
        }
    }

    private fun hostPort(s: String): Pair<String, Int>? {
        val t = s.trim(); val i = t.lastIndexOf(':'); if (i <= 0) return null
        return t.substring(0, i) to (t.substring(i + 1).toIntOrNull() ?: return null)
    }

    private fun installOverAdb() {
        val pair = pairAddr.text.toString().takeIf { it.isNotBlank() }?.let { hostPort(it) ?: return log("Адрес сопряжения: нужен вид IP:порт") }
        val code = pairCode.text.toString().trim()
        val conn = connAddr.text.toString().takeIf { it.isNotBlank() }?.let { hostPort(it) ?: return log("Адрес подключения: нужен вид IP:порт") }
        if (pair != null && code.length != 6) return log("Код сопряжения — 6 цифр")
        if (pair == null && conn == null) return log("Введите адрес и код сопряжения с экрана часов")
        if (Jobs.adbBusy) return
        Jobs.adbBusy = true; postJobs()
        val app = applicationContext
        Jobs.worker.execute {
            try {
                val adb = WatchAdb.get(app)
                if (pair != null) {
                    log("Сопряжение с ${pair.first}:${pair.second}…")
                    if (!adb.pair(pair.first, pair.second, code)) throw IllegalStateException("часы отклонили код")
                    log("Сопряжено.")
                }
                if (!adb.isConnected) {
                    val ok = if (conn != null) {
                        log("Подключаюсь к ${conn.first}:${conn.second}…"); adb.connect(conn.first, conn.second)
                    } else {
                        log("Ищу часы в сети…"); adb.setHostAddress(pair!!.first); adb.connectTls(app, 20_000)
                    }
                    if (!ok) throw IllegalStateException("не удалось подключиться — введите «Адрес подключения» с экрана «Отладка по Wi‑Fi»")
                }
                val model = adb.exec("getprop ro.product.model").trim()
                log("Подключено: $model. Устанавливаю…")
                val res = adb.install(WatchSetup.apkFile(app), replaceIncompatible = true) { log(it) }
                log(res)
                if (res.startsWith("Success")) {
                    adb.exec("am start -n ${WatchAdb.PKG}/ru.bettercompanion.wear.MainActivity")
                    WatchSetup.markInstalled(app)
                    log("Готово: приложение открыто на часах.")
                }
                try { adb.disconnect() } catch (_: Exception) {}
            } catch (e: Exception) {
                log("Ошибка: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                Jobs.adbBusy = false; postJobs()
                Jobs.ui?.let { a -> a.runOnUiThread { if (!a.isDestroyed) a.refresh() } }
            }
        }
    }

    private companion object { val ACCENT = Color.rgb(0x1E, 0x9E, 0x4A) }
}
