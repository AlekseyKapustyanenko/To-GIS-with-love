package ru.bettercompanion.wear

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import ru.bettercompanion.hybrid.Choice
import ru.bettercompanion.hybrid.Mode
import ru.bettercompanion.hybrid.ModePolicy
import ru.bettercompanion.hybrid.Situation
import ru.bettercompanion.render.common.RenderProtocol
import ru.bettercompanion.render.wear.FrameView
import ru.bettercompanion.render.wear.Link
import ru.bettercompanion.render.wear.PhoneMapController
import ru.bettercompanion.wear.map.MapKit
import ru.bettercompanion.wear.map.MapView
import ru.bettercompanion.wear.map.WorldPoint
import ru.bettercompanion.wear.map.Mercator
import ru.bettercompanion.wear.nav.Maneuver
import ru.bettercompanion.wear.nav.NavState
import ru.bettercompanion.wear.nav.PhoneLink
import ru.bettercompanion.wear.nav.WristGaze

class MainActivity : ComponentActivity(), NavState.Listener, Link.Listener {

    private lateinit var map: MapView
    private lateinit var panel: LinearLayout
    private lateinit var icon: ImageView
    private lateinit var headline: TextView
    private lateinit var details: TextView
    private lateinit var locate: TextView

    // Карта, нарисованная движком 2GIS на телефоне (когда нет тайлов: офлайн), и выбор режима
    private lateinit var frame: FrameView
    private lateinit var phone: PhoneMapController
    private lateinit var clock: android.widget.TextClock
    private lateinit var menu: FrameLayout
    private lateinit var menuRotate: TextView
    private lateinit var menuMode: TextView
    private lateinit var menuCalib: TextView
    private val prefs by lazy { getSharedPreferences("ui", MODE_PRIVATE) }
    private lateinit var status: TextView
    private val ui = android.os.Handler(Looper.getMainLooper())
    private val policy = ModePolicy()
    private var choice = Choice.AUTO
    private var mode: Mode? = null
    @Volatile private var phoneReachable = true
    /** Следует ли карта движка за позицией (сдвиг пальцем на часах её отцепляет). */
    private var phoneFollow = true
    private var phoneCheckedAt = 0L

    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var locationUpdates = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        startLocation()
    }

    /** Время последнего фикса от FLP; если FLP молчит — берём системный GPS. */
    private var lastFusedFix = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            val l = r.lastLocation ?: return
            lastFusedFix = SystemClock.elapsedRealtime()
            onOwnLocation(l, "fused")
        }
    }

    private val platformListener = LocationListener { l ->
        if (SystemClock.elapsedRealtime() - lastFusedFix > 5000) onOwnLocation(l, l.provider ?: "platform")
    }

    private fun onOwnLocation(l: android.location.Location, src: String) {
        if (NavState.phoneSendsLocation) return // патченный 2GIS присылает позицию сам
        Log.v(TAG, "location[$src] ${l.latitude},${l.longitude} acc=${l.accuracy}")
        val bearing = if (l.hasBearing()) l.bearing else null
        map.setMyLocation(l.latitude, l.longitude, bearing, l.accuracy)
        frame.setMe(l.latitude, l.longitude)
        App.instance.prefetcher.onLocation(l.latitude, l.longitude, bearing)
        onMeMoved(l.latitude, l.longitude, l.accuracy)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        // До первого фикса — последняя известная позиция, а не Москва
        val lastLat = prefs.getString("lastLat", null)?.toDoubleOrNull()
        val lastLon = prefs.getString("lastLon", null)?.toDoubleOrNull()
        if (lastLat != null && lastLon != null) map.startAt(lastLat, lastLon)
        registerReceiver(screenReceiver, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
        map.onFollowChanged = { updateLocate() }
        map.onLongPress = { toggleRotation() }
        map.onDoubleTap = { findMe() }
        locate.setOnClickListener { showMenu(true) }
        phone = PhoneMapController(this, frame)
        phone.onFollowChanged = { f -> phoneFollow = f; updateLocate() }
        phone.onLongPress = { toggleRotation() }
        phone.onDoubleTap = { findMe() }
        setRotation(prefs.getBoolean("rotate", true))
        onBackPressedDispatcher.addCallback(this, menuBack)
        onBackPressedDispatcher.addCallback(this, calibBack) // добавлен позже — срабатывает первым
        setHeadingOffset(prefs.getFloat("headingOffset", 0f))
        phone.onMessage = { text, tappable ->
            if (mode != Mode.PHONE || text == null) status.visibility = View.GONE
            else {
                status.visibility = View.VISIBLE; status.text = text
                status.setBackgroundColor(Color.argb(if (tappable) 220 else 140, 0x1F, 0x20, 0x24))
            }
        }
        status.setOnClickListener { if (phone.yielded) phone.retry() }
        applyModeExtra(intent)
        panel.setOnClickListener { details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE }

        val need = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) permissions.launch(need.toTypedArray())
    }

    // ---------------------------------------------------------------- экран погас — «найти меня» при включении

    /** Экран гас с тех пор, как мы последний раз были на экране. */
    private var slept = false
    /** Карта в этот момент не следила за мной (её сдвинули пальцем). */
    private var lostOnSleep = false
    private fun following() = if (mode == Mode.PHONE) phoneFollow else map.follow

    /**
     * Прокрутили карту, опустили руку, подняли — снова показываем себя: после паузы место, куда смотрели,
     * обычно уже не нужно, а вернуть слежение — лишний двойной тап на ходу. Если не трогали — слежение и так идёт.
     */
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> if (!slept) { slept = true; if (resumed) lostOnSleep = !following() }
                Intent.ACTION_SCREEN_ON -> if (resumed) wake()
            }
        }
    }

    private fun wake() {
        if (!slept) return
        slept = false
        val lost = lostOnSleep
        lostOnSleep = false
        if (lost && calibPrev == null) { Log.i(TAG, "screen back on, map was moved — find me"); findMe() }
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        NavState.addListener(this)
        PhoneLink.requestState(this)
        startLocation()
    }

    // ---------------------------------------------------------------- компас: стрелка «куда смотрю»

    private val sensors by lazy { getSystemService(android.hardware.SensorManager::class.java) }
    private var smoothHeading = Float.NaN
    private val compass = object : android.hardware.SensorEventListener {
        private val rot = FloatArray(9); private val ori = FloatArray(3)
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            android.hardware.SensorManager.getRotationMatrixFromVector(rot, e.values)
            android.hardware.SensorManager.getOrientation(rot, ori)
            var az = Math.toDegrees(ori[0].toDouble()).toFloat()
            @Suppress("DEPRECATION")
            az += when (windowManager.defaultDisplay.rotation) { 1 -> 90f; 2 -> 180f; 3 -> 270f; else -> 0f }
            az = (az + 360f) % 360f
            // Сглаживание по кратчайшей дуге: без дрожания стрелки
            smoothHeading = if (smoothHeading.isNaN()) az else {
                var d = az - smoothHeading
                if (d > 180) d -= 360f; if (d < -180) d += 360f
                (smoothHeading + d * 0.2f + 360f) % 360f
            }
            showHeading()
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    }

    private var debugHeading: Float? = null

    // ---------------------------------------------------------------- поправка компаса под позу руки

    /**
     * Часы, поднятые «посмотреть время», повёрнуты относительно направления ходьбы (на левой руке — влево на 30–60°).
     * Поправку человек выставляет сам (экран калибровки); на экране направление = компас + поправка.
     */
    private var headingOffset = 0f
    private lateinit var calibView: FrameLayout
    private lateinit var calibValue: TextView
    /** Поправка до входа в калибровку (назад — вернуть) и режим вращения карты, который включаем на время калибровки. */
    private var calibPrev: Float? = null
    private var calibPrevCourseUp = false
    private var calibScroll = 0f

    private fun rawHeading(): Float? = debugHeading ?: smoothHeading.takeUnless { it.isNaN() }

    private fun showHeading() {
        val h = rawHeading()?.let { (it + headingOffset + 720f) % 360f }
        map.setHeading(h); frame.setHeading(h)
    }

    private fun setHeadingOffset(deg: Float) {
        headingOffset = ((deg % 360f) + 540f) % 360f - 180f
        if (::calibValue.isInitialized) calibValue.text = offsetText()
        showHeading()
    }

    private fun offsetText(): String { val o = Math.round(headingOffset); return if (o > 0) "+$o°" else "$o°" }

    private fun startCalibration() {
        showMenu(false)
        calibPrev = headingOffset
        calibPrevCourseUp = map.courseUp
        map.courseUp = true; frame.rotateWithHeading = true // крутим карту, а не стрелку: улица должна встать вверх
        calibScroll = 0f
        calibValue.text = offsetText()
        calibView.visibility = View.VISIBLE; calibView.bringToFront()
        locate.visibility = View.GONE; clock.visibility = View.GONE; panel.alpha = 0f // кнопка меню, время и манёвр мешают «Готово»
        calibBack.isEnabled = true
    }

    private fun finishCalibration(save: Boolean) {
        val prev = calibPrev ?: return
        calibPrev = null
        if (save) prefs.edit().putFloat("headingOffset", headingOffset).apply() else setHeadingOffset(prev)
        map.courseUp = calibPrevCourseUp; frame.rotateWithHeading = calibPrevCourseUp
        calibView.visibility = View.GONE
        locate.visibility = View.VISIBLE; clock.visibility = View.VISIBLE; panel.alpha = 1f
        calibBack.isEnabled = false
        updateMenu()
    }

    private val calibBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = finishCalibration(save = false)
    }

    /** Колёсико/безель в калибровке: по часовой — карта по часовой, ~3° на щелчок безеля Galaxy Watch. */
    private fun calibRotary(e: android.view.MotionEvent): Boolean {
        if (e.action != android.view.MotionEvent.ACTION_SCROLL || !e.isFromSource(android.view.InputDevice.SOURCE_ROTARY_ENCODER)) return false
        val k = android.view.ViewConfiguration.get(this).scaledVerticalScrollFactor
        calibScroll += e.getAxisValue(android.view.MotionEvent.AXIS_SCROLL) * k / (128f * resources.displayMetrics.density) * 2f * CALIB_STEP
        val steps = (calibScroll / CALIB_STEP).toInt() // целыми шагами: значение не «плывёт» дробями
        if (steps != 0) { calibScroll -= steps * CALIB_STEP; setHeadingOffset(headingOffset + steps * CALIB_STEP) }
        return true
    }

    // ---------------------------------------------------------------- экран при навигации

    /** Во время навигации экран не гаснет, пока часы подняты «посмотреть время»; опустил руку — обычный тайм-аут. */
    private val gaze by lazy { WristGaze(sensors) { updateKeepScreen() } }
    private var resumed = false

    private fun syncGaze() {
        if (resumed && NavState.active) gaze.start() else gaze.stop()
        updateKeepScreen()
    }

    private fun updateKeepScreen() {
        if (NavState.active && gaze.looking) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun startCompass() {
        if (debugHeading != null) return
        val s = sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR)
            ?: sensors.getDefaultSensor(android.hardware.Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
        if (s == null) { Log.i(TAG, "компаса нет — стрелка по курсу GPS"); return }
        sensors.registerListener(compass, s, android.hardware.SensorManager.SENSOR_DELAY_UI)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        wake()
        syncGaze()
        startCompass()
        map.requestFocus() // для rotary-ввода
        Link.listener = this
        checkPhone()
        ui.postDelayed(loop, 1500) // сначала узнать, не идёт ли навигация (иначе офлайн-старт запустил бы движок)
    }

    override fun onPause() {
        lostOnSleep = !following() // экран может погаснуть уже после паузы
        sensors.unregisterListener(compass)
        resumed = false
        syncGaze()
        ui.removeCallbacks(loop)
        Link.listener = null
        if (mode == Mode.PHONE) phone.stop()
        mode = null
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); applyModeExtra(intent); evaluate() }

    /** Для тестов: am start … --es mode auto|tiles|phone */
    private fun applyModeExtra(i: Intent?) {
        when (i?.getStringExtra("mode")) { "auto" -> choice = Choice.AUTO; "tiles" -> choice = Choice.TILES; "phone" -> choice = Choice.PHONE }
        // … --ef heading 60 — подменить компас (в эмуляторе он всегда смотрит на север)
        if (i?.hasExtra("heading") == true) {
            debugHeading = i.getFloatExtra("heading", 0f); sensors.unregisterListener(compass)
            showHeading()
        }
        // … --es icon <ключ 2GIS> — показать панель манёвра с этой иконкой (проверка ManeuverIcons)
        i?.getStringExtra("icon")?.let { k -> NavState.setManeuver(ru.bettercompanion.wear.nav.Maneuver(k, k, "", null, emptyList())) }
        // … --es route <encoded polyline 1e-6> — проверить линию маршрута без 2GIS
        i?.getStringExtra("route")?.let { r -> NavState.setRoute(ru.bettercompanion.wear.nav.Polyline.decode(r).map { WorldPoint.of(it.first, it.second) }) }
        // … --es me lat,lon — подменить позицию (как будто её прислал телефон; свой GPS после этого не слушаем)
        i?.getStringExtra("me")?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }?.takeIf { it.size == 2 }
            ?.let { (lat, lon) -> NavState.setPhoneLocation(lat, lon, null, null, 5f) }
    }

    // ---------------------------------------------------------------- режим: тайлы / карта с телефона

    private val loop = object : Runnable { override fun run() { evaluate(); ui.postDelayed(this, 2000) } }

    private fun online(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        return caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true && !MapKit.tiles.looksOffline()
    }

    /** Кнопка меню справа всегда видна; синяя — карта отошла от меня (в меню «Найти меня»). */
    private fun updateLocate() {
        val follow = if (mode == Mode.PHONE) phoneFollow else map.follow
        locate.setTextColor(if (follow) Color.rgb(0x50, 0x50, 0x55) else Color.rgb(0x1E, 0x6F, 0xF0))
    }

    /** «Найти меня»: к позиции и к масштабу, с которым карта открывается (несколько кварталов). */
    private fun findMe() {
        if (mode == Mode.PHONE) phone.recenter(resetZoom = true) // движок сам вернёт камеру к позиции
        else map.flyHome(DEFAULT_ZOOM)
        map.follow = true
        updateLocate()
    }

    // ---------------------------------------------------------------- вращение карты и меню

    private fun setRotation(on: Boolean) {
        map.courseUp = on
        frame.rotateWithHeading = on
        prefs.edit().putBoolean("rotate", on).apply()
        updateMenu()
    }

    private fun toggleRotation() {
        setRotation(!map.courseUp)
        Toast.makeText(this, if (map.courseUp) "Карта вращается вместе с вами" else "Север вверху", Toast.LENGTH_SHORT).show()
    }

    private fun modeText() = when (choice) {
        Choice.AUTO -> "Авто: " + (if (mode == Mode.PHONE) "офлайн" else "тайлы")
        Choice.TILES -> "Только тайлы"
        Choice.PHONE -> "Только офлайн"
    }

    private fun updateMenu() {
        if (!::menuRotate.isInitialized) return
        menuRotate.text = if (map.courseUp) "↻  По направлению" else "↑  Север сверху"
        menuMode.text = modeText()
        menuCalib.text = "∠  Направление ${offsetText()}"
    }

    private val menuBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showMenu(false)
    }

    private fun showMenu(show: Boolean) {
        updateMenu()
        menuBack.isEnabled = show
        menu.visibility = if (show) View.VISIBLE else View.GONE
        if (show) menu.bringToFront()
    }

    private fun checkPhone() {
        val now = SystemClock.elapsedRealtime()
        if (now - phoneCheckedAt < 10_000) return
        phoneCheckedAt = now
        com.google.android.gms.wearable.Wearable.getCapabilityClient(applicationContext)
            .getCapability("bc_render_phone", com.google.android.gms.wearable.CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { phoneReachable = it.nodes.isNotEmpty() }
            .addOnFailureListener { phoneReachable = false }
    }

    private fun evaluate() {
        checkPhone()
        if (mode == Mode.PHONE) map.invalidate() // тайловая карта под кадрами пробует сеть
        val d = policy.decide(Situation(choice, NavState.active, online(), map.missingRatio, phoneReachable, phone.yielded),
            SystemClock.elapsedRealtime())
        if (d.mode != mode) {
            val prev = mode; mode = d.mode
            Log.i(TAG, "mode $prev → ${d.mode} (${d.reason})")
            if (d.mode == Mode.PHONE) {
                frame.visibility = View.VISIBLE
                phone.start()
                phoneFollow = map.follow
                if (!map.follow) Link.send(this, RenderProtocol.CAMERA, "${map.centerLat},${map.centerLon}".toByteArray())
                else Link.send(this, RenderProtocol.RECENTER, ByteArray(0))
                frame.requestFocus()
            } else {
                if (prev == Mode.PHONE) phone.stop()
                frame.visibility = View.GONE; status.visibility = View.GONE
                map.requestFocus()
            }
            updateLocate()
            locate.bringToFront(); menu.bringToFront()
        }
        updateMenu()
    }

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean {
        if (calibPrev != null && calibRotary(ev)) return true
        if (mode == Mode.PHONE && phone.onRotary(ev)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    // Link (кадры движка с телефона)
    override fun onFrame(bitmap: android.graphics.Bitmap, gid: Int, cam: ru.bettercompanion.render.wear.FrameCam?) {
        if (mode == Mode.PHONE) phone.onFrame(bitmap, gid, cam)
    }
    override fun onStatus(text: String) {
        phone.onStatus(text)
        if (phone.yielded && mode == Mode.PHONE && choice == Choice.AUTO) evaluate()
    }

    override fun onStop() {
        meWorld?.let { prefs.edit().putString("lastLat", Mercator.lat(it.y).toString()).putString("lastLon", Mercator.lon(it.x).toString()).apply() }
        NavState.removeListener(this)
        stopLocation()
        super.onStop()
    }

    // ---------------------------------------------------------------- NavState

    override fun onManeuver(m: Maneuver?) {
        if (m == null) { panel.visibility = View.GONE; return }
        panel.visibility = View.VISIBLE
        headline.text = m.headline
        details.text = m.details
        details.visibility = if (m.details.isBlank()) View.GONE else details.visibility
        icon.setImageDrawable(ManeuverIcons.get(this, m.iconKey))
    }

    override fun onNavigationActive(active: Boolean) {
        if (::phone.isInitialized) evaluate()
        syncGaze()
        if (!active) {
            if (NavState.maneuver != null) {
                headline.text = "Навигация завершена"
                details.visibility = View.GONE
                icon.setImageDrawable(ManeuverIcons.get(this, "finish"))
                panel.postDelayed({ if (!NavState.active) panel.visibility = View.GONE }, 8000)
            }
        }
    }

    override fun onPhoneLocation(lat: Double, lon: Double, bearing: Float?, speed: Float?, accuracy: Float) {
        map.setMyLocation(lat, lon, bearing, accuracy)
        frame.setMe(lat, lon)
        App.instance.prefetcher.onLocation(lat, lon, bearing)
        onMeMoved(lat, lon, accuracy)
    }

    override fun onRoute(points: List<WorldPoint>) {
        routeProgress.setRoute(points) // новый маршрут (в т.ч. перестроение) — отсчёт пройденного заново
        drawRemainingRoute()
        App.instance.prefetcher.onRoute(points)
    }

    // ---------------------------------------------------------------- остаток маршрута

    private val routeProgress = ru.bettercompanion.wear.nav.RouteProgress()
    private var meWorld: WorldPoint? = null
    private var meAccuracy = 0f

    private fun onMeMoved(lat: Double, lon: Double, accuracy: Float) {
        meWorld = WorldPoint.of(lat, lon); meAccuracy = accuracy
        if (NavState.route.size > 1) drawRemainingRoute()
    }

    /** Как в 2GIS: пройденное не рисуем, только остаток — от точки на линии напротив меня до финиша. */
    private fun drawRemainingRoute() {
        val s = routeProgress.split(meWorld, meAccuracy)
        val points = s.points.subList(s.split, s.points.size)
        map.setRoute(points)
        // Пешеходный/ОТ-маршрут основного 2GIS — и поверх карты движка (сам движок умеет только авто)
        frame.setRoute(DoubleArray(points.size) { ru.bettercompanion.wear.map.Mercator.lat(points[it].y) },
            DoubleArray(points.size) { ru.bettercompanion.wear.map.Mercator.lon(points[it].x) })
    }

    // ---------------------------------------------------------------- геолокация

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (locationUpdates) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).setMinUpdateIntervalMillis(500L).build()
        fused.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
        fused.lastLocation.addOnSuccessListener { l -> if (l != null) onOwnLocation(l, "fused-last") }
        // Запасной путь: системные провайдеры (на часах без GMS-локации, в эмуляторе и т.п.)
        val lm = getSystemService(LocationManager::class.java)
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 1000L, 0f, platformListener, Looper.getMainLooper())
            } catch (t: Throwable) {
                Log.w(TAG, "provider $p: $t")
            }
        }
        Log.i(TAG, "location updates started")
        locationUpdates = true
    }

    private fun stopLocation() {
        if (!locationUpdates) return
        fused.removeLocationUpdates(locationCallback)
        getSystemService(LocationManager::class.java).removeUpdates(platformListener)
        locationUpdates = false
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun buildUi(): View {
        val root = FrameLayout(this)
        map = MapView(this)
        root.addView(map, FrameLayout.LayoutParams(-1, -1))
        frame = FrameView(this).apply { visibility = View.GONE }
        root.addView(frame, FrameLayout.LayoutParams(-1, -1))
        // Время — плашкой внизу (верх экрана свободен: при вращении по направлению маршрут уходит вверх)
        clock = android.widget.TextClock(this).apply {
            format24Hour = "HH:mm"; format12Hour = "h:mm"
            setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10f), dp(2f), dp(10f), dp(2f))
            background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(Color.argb(200, 0x1F, 0x20, 0x24)) }
        }
        root.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10f) })
        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f)); visibility = View.GONE
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { marginStart = dp(24f); marginEnd = dp(24f) })

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(6f), dp(14f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(22f).toFloat(); setColor(Color.argb(225, 0x1F, 0x20, 0x24))
            }
            visibility = View.GONE
        }
        icon = ImageView(this)
        panel.addView(icon, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginEnd = dp(8f) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headline = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2
        }
        details = TextView(this).apply {
            setTextColor(Color.rgb(0xC8, 0xC8, 0xC8)); textSize = 12f; maxLines = 3; visibility = View.GONE
        }
        texts.addView(headline); texts.addView(details)
        panel.addView(texts)
        root.addView(panel, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(36f); marginStart = dp(30f); marginEnd = dp(30f)
        })

        locate = TextView(this).apply {
            text = "≡"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(Color.rgb(0x50, 0x50, 0x55))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            elevation = dp(3f).toFloat()
            contentDescription = "Меню"
        }
        root.addView(locate, FrameLayout.LayoutParams(dp(40f), dp(40f), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(10f)
        })

        // Меню: найти меня, вращение карты, источник карты. Тап мимо кнопок — закрыть.
        menu = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(200, 0, 0, 0)); visibility = View.GONE; isClickable = true
            elevation = dp(8f).toFloat() // выше кнопки меню (у неё тень 3dp)
            setOnClickListener { showMenu(false) }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        fun item(text: String, onClick: (TextView) -> Unit) = TextView(this).apply {
            this.text = text; setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER; isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(Color.rgb(0x2C, 0x2E, 0x33)) }
            setOnClickListener { onClick(this) }
        }.also { col.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8f) }) }
        item("◎  Найти меня") { findMe(); showMenu(false) }
        menuRotate = item("") { setRotation(!map.courseUp) }
        menuMode = item("") { choice = Choice.entries[(choice.ordinal + 1) % Choice.entries.size]; evaluate() }
        menuCalib = item("") { startCalibration() }
        menu.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { marginStart = dp(34f); marginEnd = dp(34f) })
        root.addView(menu, FrameLayout.LayoutParams(-1, -1))
        root.addView(buildCalibration(), FrameLayout.LayoutParams(-1, -1))
        return root
    }

    /** Экран калибровки поверх карты: подсказка, значение, ↺/↻ (для часов без колёсика), сброс и «Готово». */
    private fun buildCalibration(): View {
        calibView = FrameLayout(this).apply { visibility = View.GONE; elevation = dp(8f).toFloat(); isClickable = true }
        fun pill(text: String, size: Float, onClick: () -> Unit) = TextView(this).apply {
            this.text = text; setTextColor(Color.WHITE); textSize = size; gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(Color.argb(225, 0x2C, 0x2E, 0x33)) }
            setOnClickListener { onClick() }
        }
        val hint = TextView(this).apply {
            text = "Встаньте лицом вдоль улицы.\nПоверните карту: улица вверх"
            setTextColor(Color.WHITE); textSize = 11f; gravity = Gravity.CENTER
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(Color.argb(200, 0x1F, 0x20, 0x24)) }
        }
        calibView.addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(26f); marginStart = dp(30f); marginEnd = dp(30f) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // Стрелки — куда повернётся карта (поправка растёт → карта против часовой)
        row.addView(pill("↺", 24f) { setHeadingOffset(headingOffset + 5f) })
        calibValue = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setShadowLayer(dp(3f).toFloat(), 0f, 0f, Color.BLACK)
            setOnClickListener { setHeadingOffset(0f) } // тап по числу — сброс
        }
        row.addView(calibValue, LinearLayout.LayoutParams(dp(64f), -2))
        row.addView(pill("↻", 24f) { setHeadingOffset(headingOffset - 5f) })
        calibView.addView(row, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(56f) })
        calibView.addView(pill("Готово", 13f) { finishCalibration(save = true) },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16f) })
        // Тап мимо кнопок ничего не делает (калибровка перехватывает касания, карту в это время не двигаем)
        return calibView
    }

    companion object {
        private const val TAG = "BC/MainActivity"
        /** Шаг поправки направления колёсиком, градусы. */
        private const val CALIB_STEP = 3f
        /** Масштаб «несколько кварталов» тайловой карты: с ним она открывается, к нему возвращает «Найти меня». */
        private const val DEFAULT_ZOOM = 15.0

        fun launch(context: Context) {
            try {
                context.startActivity(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } catch (t: Throwable) {
                android.util.Log.w("BC/MainActivity", "launch failed: $t")
            }
        }
    }
}
