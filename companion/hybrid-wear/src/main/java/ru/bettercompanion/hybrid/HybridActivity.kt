package ru.bettercompanion.hybrid

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import ru.bettercompanion.render.common.RenderProtocol as P
import ru.bettercompanion.render.wear.FrameView
import ru.bettercompanion.render.wear.Link
import ru.bettercompanion.render.wear.PhoneMapController
import ru.bettercompanion.wear.map.MapKit
import ru.bettercompanion.wear.map.MapView

/**
 * Гибрид: обычно — тайловая карта (быстро, экономно, с кэшем), без интернета — карта, которую рисует
 * движок 2GIS на телефоне по офлайн-данным. Подсказки манёвров берутся из уведомления стокового 2GIS
 * (пересылает render-phone), поэтому переподписывать 2GIS не нужно.
 *
 * Тап по метке режима: АВТО → ТАЙЛЫ → ТЕЛЕФОН → АВТО.
 */
class HybridActivity : Activity(), Link.Listener {

    private lateinit var map: MapView
    private lateinit var frame: FrameView
    private lateinit var phone: PhoneMapController
    private lateinit var chip: TextView
    private lateinit var status: TextView
    private lateinit var panel: LinearLayout
    private lateinit var navIcon: ImageView
    private lateinit var navTitle: TextView
    private lateinit var navText: TextView

    private val h = Handler(Looper.getMainLooper())
    private val policy = ModePolicy()
    private var choice = Choice.AUTO
    private var mode: Mode? = null
    private var reason = ""
    private var navActive = false
    @Volatile private var phoneReachable = true
    private var phoneCheckedAt = 0L
    private var lastLat = Double.NaN; private var lastLon = Double.NaN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        phone = PhoneMapController(this, frame)
        phone.onMessage = { text, tappable ->
            if (mode != Mode.PHONE || text == null) status.visibility = View.GONE
            else {
                status.visibility = View.VISIBLE; status.text = text
                status.setBackgroundColor(if (tappable) Color.argb(220, 0x1F, 0x20, 0x24) else Color.argb(140, 0x1F, 0x20, 0x24))
            }
        }
        status.setOnClickListener { if (phone.yielded) phone.retry() }
        chip.setOnClickListener {
            choice = Choice.entries[(choice.ordinal + 1) % Choice.entries.size]
            evaluate()
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
        applyModeExtra(intent)
        Link.lastNav?.let { onNav(it) }
        Link.lastNavIcon?.let { onNavIcon(it) }
    }

    /** Для тестов: am start … --es mode auto|tiles|phone */
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); applyModeExtra(intent); evaluate() }

    private fun applyModeExtra(i: android.content.Intent?) {
        when (i?.getStringExtra("mode")) { "auto" -> choice = Choice.AUTO; "tiles" -> choice = Choice.TILES; "phone" -> choice = Choice.PHONE }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        startLocation()
    }

    override fun onResume() {
        super.onResume()
        Link.listener = this
        startLocation()
        Link.send(this, P.NAV_REQUEST, ByteArray(0))
        checkPhone()
        h.postDelayed(loop, if (Link.lastNav != null) 0 else 1500)
    }

    override fun onPause() {
        h.removeCallbacks(loop)
        Link.listener = null
        stopLocation()
        if (mode == Mode.PHONE) phone.stop()
        mode = null // при возврате режим выберем заново
        super.onPause()
    }

    // ------------------------------------------------------------------ выбор режима

    private val loop = object : Runnable {
        override fun run() { evaluate(); h.postDelayed(this, 2000) }
    }

    private fun online(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        return validated && !MapKit.tiles.looksOffline()
    }

    private fun checkPhone() {
        val now = SystemClock.elapsedRealtime()
        if (now - phoneCheckedAt < 10_000) return
        phoneCheckedAt = now
        Wearable.getCapabilityClient(applicationContext).getCapability("bc_render_phone", CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { phoneReachable = it.nodes.isNotEmpty() }
            .addOnFailureListener { phoneReachable = false }
    }

    private fun evaluate() {
        checkPhone()
        // Тайловая карта под кадрами телефона не перерисовывается сама — без отрисовки нет и повторных
        // загрузок, и мы не узнаем, что сеть вернулась. Раз в 2 с даём ей попробовать.
        if (mode == Mode.PHONE) map.invalidate()
        val s = Situation(choice, navActive, online(), map.missingRatio, phoneReachable, phone.yielded)
        val d = policy.decide(s, SystemClock.elapsedRealtime())
        reason = d.reason
        if (d.mode != mode) switchTo(d.mode)
        chip.text = when (choice) {
            Choice.AUTO -> "АВТО · " + if (mode == Mode.PHONE) "телефон" else "тайлы"
            Choice.TILES -> "ТАЙЛЫ"
            Choice.PHONE -> "ТЕЛЕФОН"
        }
    }

    private fun switchTo(m: Mode) {
        val prev = mode
        mode = m
        Log.i(TAG, "mode $prev → $m ($reason) online=${online()} missing=${map.missingRatio}")
        when (m) {
            Mode.PHONE -> {
                frame.visibility = View.VISIBLE
                phone.start()
                // Показать на движке ту же точку, что была на тайлах (если пользователь уводил карту)
                if (!map.follow) Link.send(this, P.CAMERA, "${map.centerLat},${map.centerLon}".toByteArray())
                else Link.send(this, P.RECENTER, ByteArray(0))
                frame.requestFocus()
            }
            Mode.TILES -> {
                if (prev == Mode.PHONE) phone.stop()
                frame.visibility = View.GONE
                status.visibility = View.GONE
                map.requestFocus()
            }
        }
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (mode == Mode.PHONE && phone.onRotary(ev)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    // ------------------------------------------------------------------ Link (телефон)

    override fun onFrame(bitmap: Bitmap, gid: Int) { if (mode == Mode.PHONE) phone.onFrame(bitmap, gid) }

    override fun onStatus(text: String) {
        phone.onStatus(text)
        if (phone.yielded && mode == Mode.PHONE && choice == Choice.AUTO) evaluate()
    }

    /** {"active":true,"title":"150 м","text":"…","progress":0..100,"extra":[…]} из уведомления 2GIS. */
    override fun onNav(json: String) {
        try {
            Log.d(TAG, "nav $json")
            val o = JSONObject(json)
            val active = o.optBoolean("active")
            if (active != navActive) { navActive = active; evaluate() }
            if (!active) { panel.visibility = View.GONE; return }
            // text — манёвр ("Go up the ground-level pedestrian crossing"), extra[0] — "8 min · 600 m · Some place"
            val lines = o.optString("text").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            val summary = o.optJSONArray("extra")?.optString(0)?.takeIf { it.isNotBlank() }
            navTitle.text = o.optString("title").ifBlank { lines.firstOrNull() ?: "" }
            navText.text = summary ?: (if (o.optString("title").isBlank()) lines.drop(1) else lines).joinToString(" · ")
            navText.visibility = if (navText.text.isNullOrBlank()) View.GONE else View.VISIBLE
            panel.visibility = View.VISIBLE
        } catch (t: Throwable) {
            Log.w(TAG, "nav: $t")
        }
    }

    override fun onNavIcon(icon: Bitmap) { navIcon.setImageBitmap(icon) }

    // ------------------------------------------------------------------ геолокация (как в компаньоне)

    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var locationUpdates = false
    private var lastFusedFix = 0L
    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            val l = r.lastLocation ?: return
            lastFusedFix = SystemClock.elapsedRealtime(); onLocation(l)
        }
    }
    private val platformListener = LocationListener { l ->
        if (SystemClock.elapsedRealtime() - lastFusedFix > 5000) onLocation(l)
    }

    private fun onLocation(l: android.location.Location) {
        val bearing = if (l.hasBearing()) l.bearing else null
        map.setMyLocation(l.latitude, l.longitude, bearing, l.accuracy)
        MapKit.prefetcher.onLocation(l.latitude, l.longitude, bearing)
        lastLat = l.latitude; lastLon = l.longitude
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (locationUpdates) return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).setMinUpdateIntervalMillis(500L).build()
        fused.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
        fused.lastLocation.addOnSuccessListener { l -> if (l != null) onLocation(l) }
        val lm = getSystemService(LocationManager::class.java)
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 1000L, 0f, platformListener, Looper.getMainLooper())
            } catch (t: Throwable) { Log.w(TAG, "provider $p: $t") }
        }
        locationUpdates = true
    }

    private fun stopLocation() {
        if (!locationUpdates) return
        fused.removeLocationUpdates(locationCallback)
        getSystemService(LocationManager::class.java).removeUpdates(platformListener)
        locationUpdates = false
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun buildUi(): View {
        val root = FrameLayout(this)
        map = MapView(this)
        root.addView(map, FrameLayout.LayoutParams(-1, -1))
        frame = FrameView(this).apply { visibility = View.GONE }
        root.addView(frame, FrameLayout.LayoutParams(-1, -1))

        chip = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 11f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10f), dp(3f), dp(10f), dp(3f))
            background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(Color.argb(200, 0x1F, 0x20, 0x24)) }
            text = "АВТО"
        }
        root.addView(chip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(14f) })

        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f)); visibility = View.GONE
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { marginStart = dp(24f); marginEnd = dp(24f) })

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(5f), dp(12f), dp(5f))
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(Color.argb(225, 0x1F, 0x20, 0x24)) }
            visibility = View.GONE
        }
        navIcon = ImageView(this)
        panel.addView(navIcon, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginEnd = dp(8f) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navTitle = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END }
        navText = TextView(this).apply { setTextColor(Color.rgb(0xC8, 0xC8, 0xC8)); textSize = 12f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END }
        texts.addView(navTitle); texts.addView(navText)
        panel.addView(texts)
        root.addView(panel, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(18f); marginStart = dp(34f); marginEnd = dp(34f)
        })
        return root
    }

    companion object { private const val TAG = "BC/Hybrid" }
}
