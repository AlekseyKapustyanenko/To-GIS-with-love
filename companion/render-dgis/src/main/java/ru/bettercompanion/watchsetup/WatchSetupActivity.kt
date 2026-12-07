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
    private val io = Executors.newSingleThreadExecutor()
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
        text("To GIS with love ${bundled?.versionName ?: ""}", 20f, bold = true)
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

        setContentView(ScrollView(this).apply { setBackgroundColor(Color.WHITE); addView(col) })
        refresh()
    }

    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }

    private fun log(s: String) = runOnUiThread { logView.append((if (logView.text.isEmpty()) "" else "\n") + s) }

    private fun btStatus(s: String) = runOnUiThread { btLog.text = s; btLog.visibility = View.VISIBLE }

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
        updateBtn.isEnabled = false; updateBtn.alpha = 0.5f
        btStatus("Отправляю приложение на «${w.name}»…")
        io.execute {
            var err: String? = null
            val ok = try { WatchSetup.sendOverDataLayer(this, w.id) } catch (e: Exception) { err = e.message; false }
            btStatus(if (ok) "Отправлено. На часах: если попросят, включите «Установка неизвестных приложений», затем нажмите «Обновить»."
                     else "Не удалось отправить${err?.let { ": $it" } ?: ""}. Попробуйте ещё раз или установите по Wi‑Fi.")
            runOnUiThread { updateBtn.isEnabled = true; updateBtn.alpha = 1f }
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
        installBtn.isEnabled = false
        io.execute {
            try {
                val adb = WatchAdb.get(this)
                if (pair != null) {
                    log("Сопряжение с ${pair.first}:${pair.second}…")
                    if (!adb.pair(pair.first, pair.second, code)) throw IllegalStateException("часы отклонили код")
                    log("Сопряжено.")
                }
                if (!adb.isConnected) {
                    val ok = if (conn != null) {
                        log("Подключаюсь к ${conn.first}:${conn.second}…"); adb.connect(conn.first, conn.second)
                    } else {
                        log("Ищу часы в сети…"); adb.setHostAddress(pair!!.first); adb.connectTls(this, 20_000)
                    }
                    if (!ok) throw IllegalStateException("не удалось подключиться — введите «Адрес подключения» с экрана «Отладка по Wi‑Fi»")
                }
                val model = adb.exec("getprop ro.product.model").trim()
                log("Подключено: $model. Устанавливаю…")
                val res = adb.install(WatchSetup.apkFile(this), replaceIncompatible = true) { log(it) }
                log(res)
                if (res.startsWith("Success")) {
                    adb.exec("am start -n ${WatchAdb.PKG}/ru.bettercompanion.wear.MainActivity")
                    WatchSetup.markInstalled(this)
                    log("Готово: приложение открыто на часах.")
                }
                try { adb.disconnect() } catch (_: Exception) {}
            } catch (e: Exception) {
                log("Ошибка: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                runOnUiThread { installBtn.isEnabled = true }
                refresh()
            }
        }
    }

    private companion object { val ACCENT = Color.rgb(0x1E, 0x9E, 0x4A) }
}
