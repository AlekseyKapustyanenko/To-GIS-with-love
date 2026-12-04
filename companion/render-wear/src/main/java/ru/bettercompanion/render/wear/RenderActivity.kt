package ru.bettercompanion.render.wear

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * Карта, нарисованная движком 2GIS на телефоне (работает и без интернета — офлайн-данные 2GIS).
 * Жесты: перетаскивание, щипок, двойной тап (+), колёсико/безель (масштаб), долгое нажатие — к себе.
 */
class RenderActivity : Activity(), Link.Listener {

    private lateinit var phone: PhoneMapController
    private lateinit var status: TextView
    private lateinit var trip: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this)
        val view = FrameView(this)
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        trip = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(200, 0x1F, 0x20, 0x24)); setPadding(24, 8, 24, 8)
            visibility = View.GONE
        }
        root.addView(trip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 40 })
        status = TextView(this).apply {
            setTextColor(Color.DKGRAY); textSize = 13f; gravity = Gravity.CENTER; text = "Подключаюсь к телефону…"
            setPadding(24, 16, 24, 16)
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { marginStart = 40; marginEnd = 40 })
        setContentView(root)
        phone = PhoneMapController(this, view)
        phone.onMessage = { text, tappable ->
            if (text == null) status.visibility = View.GONE
            else {
                status.visibility = View.VISIBLE; status.text = text
                status.setTextColor(if (tappable) Color.WHITE else Color.DKGRAY)
                status.setBackgroundColor(if (tappable) Color.argb(220, 0x1F, 0x20, 0x24) else Color.TRANSPARENT)
            }
        }
        status.setOnClickListener { if (phone.yielded) phone.retry() }
    }

    override fun onResume() {
        super.onResume()
        Link.listener = this
        phone.view.requestFocus()
        phone.start()
    }

    override fun onPause() {
        Link.listener = null
        phone.stop()
        super.onPause()
    }

    override fun onFrame(bitmap: Bitmap, gid: Int) = phone.onFrame(bitmap, gid)
    override fun onStatus(text: String) = phone.onStatus(text)

    override fun onTrip(json: String) {
        try {
            // updateTrip движка: {"NavigationStarted":true,"State":{"ManeuverDistance":86,"ManeuverRoad":"…","TotalTime":…}}
            val o = JSONObject(json)
            val st = o.optJSONObject("State")
            if (!o.optBoolean("NavigationStarted") || st == null) { trip.visibility = View.GONE; return }
            val d = st.optInt("ManeuverDistance", -1)
            val dist = when { d < 0 -> ""; d < 1000 -> "$d м"; else -> String.format("%.1f км", d / 1000f) }
            val road = st.optString("ManeuverRoad").ifBlank { st.optString("ManeuverTitle") }
            val total = st.optInt("TotalTime", -1).takeIf { it >= 0 }?.let { "${(it + 59) / 60} мин" } ?: ""
            trip.text = listOf("$dist  $road".trim(), total).filter { it.isNotBlank() }.joinToString("\n")
            trip.visibility = View.VISIBLE
        } catch (t: Throwable) {
            Log.w("BC/RenderActivity", "trip: $t")
        }
    }
}
