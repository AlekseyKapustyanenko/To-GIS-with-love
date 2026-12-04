package ru.bettercompanion.render.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.Wearable
import ru.bettercompanion.render.common.RenderProtocol
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Держит подключение к движку 2GIS и транслирует кадры на часы.
 * Управление потоком: не больше [MAX_IN_FLIGHT] неподтверждённых кадров, всегда шлём самый свежий.
 */
class RenderService : Service(), CarEngine.Listener {

    interface UiListener {
        fun onFrame(bitmap: Bitmap) {}
        fun onStatus(text: String) {}
        fun onTrip(json: String) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()
    private var engine: CarEngine? = null

    /** Нода часов, которой шлём кадры (null — только локальный просмотр). */
    @Volatile private var watchNode: String? = null
    @Volatile private var maxFps = 8
    /** Во время жестов/анимации — пожиже, в покое — один чёткий кадр. */
    private val qualityMoving = 50
    private val qualityStill = 80
    @Volatile private var lastActivityAt = 0L
    /** Последнее сообщение от часов (ACK, жест, keep-alive). */
    @Volatile private var lastHeardAt = 0L

    fun heard() { lastHeardAt = SystemClock.elapsedRealtime() }

    /**
     * Часы пропали (приложение убито, вышли из зоны Bluetooth) и не прислали STOP — без этого движок
     * рисовал бы на телефоне бесконечно (замер: ~100 % ядра эмулятора и ~50 КБ/с в эфир впустую).
     * Живые часы шлют ACK на каждый кадр, а без кадров — START раз в 3 с.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            val silent = SystemClock.elapsedRealtime() - lastHeardAt
            if (watchNode != null && engine != null && engine?.externalSurface == null && silent > WATCH_SILENCE_MS) {
                android.util.Log.i("BC/RenderService", "watch silent ${silent} ms — stopping engine")
                watchNode = null
                stopSelf(); return
            }
            main.postDelayed(this, 5000)
        }
    }
    @Volatile private var lastSentQuality = 0

    private val lock = Object()
    private var pending: Bitmap? = null
    private var pendingGid = 0
    /** Жест, отражённый в последнем кадре от движка. */
    @Volatile private var lastFrameGid = 0
    private var inFlight = 0
    private var lastSent = 0L
    private var seq = 0
    private var sentBytes = 0L
    private var sentFrames = 0
    private var winStart = 0L; private var winFrames = 0; private var winBytes = 0L
    /** Последний кадр — чтобы сразу показать его вновь открытым часам. */
    @Volatile private var lastFrame: Bitmap? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        startInForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START, null -> {
                val w = intent?.getIntExtra(EXTRA_W, 454) ?: 454
                val h = intent?.getIntExtra(EXTRA_H, 454) ?: 454
                val dpi = intent?.getIntExtra(EXTRA_DPI, 320) ?: 320
                val dark = intent?.getBooleanExtra(EXTRA_DARK, false) ?: false
                maxFps = (intent?.getIntExtra(EXTRA_FPS, 8) ?: 8).coerceIn(1, 30)
                intent?.getStringExtra(EXTRA_NODE)?.let { watchNode = it }
                if (yielded && !(intent?.getBooleanExtra(EXTRA_FORCE, false) ?: false)) {
                    // 2GIS открыт на телефоне: keep-alive с часов не должен его закрывать
                    onStatus(YIELD_TEXT)
                    if (engine == null) stopSelf()
                    return START_NOT_STICKY
                }
                if (engine == null && DgisNotificationWatcher.mainNavigationActive() == true &&
                    !(intent?.getBooleanExtra(EXTRA_FORCE, false) ?: false)) {
                    yielded = true
                    onStatus(NAV_TEXT)
                    stopSelf()
                    return START_NOT_STICKY
                }
                yielded = false
                heard(); main.removeCallbacks(watchdog); main.postDelayed(watchdog, 5000)
                lastParams = intent?.let { Intent(it).putExtra(EXTRA_FORCE, true) }
                synchronized(lock) { inFlight = 0; if (pending == null) pending = lastFrame }
                pump()
                val e = engine ?: CarEngine(this, this).also { engine = it }
                e.start(w, h, dpi, dark)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(watchdog)
        engine?.stop(); engine = null
        if (!yielded) watchNode?.let { send(it, RenderProtocol.STATUS, "Телефон остановил трансляцию".toByteArray()) }
        sender.shutdown()
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ команды от часов/UI

    fun scroll(dx: Float, dy: Float, gid: Int = 0) { touch(); engine?.scroll(dx, dy, gid); scheduleSettle() }
    fun scale(fx: Float, fy: Float, f: Float, gid: Int = 0) { touch(); engine?.scale(fx, fy, f, gid); scheduleSettle() }
    fun fling(vx: Float, vy: Float) { touch(); engine?.fling(vx, vy) }
    private fun touch() { lastActivityAt = SystemClock.elapsedRealtime() }
    fun recenter() = engine?.recenter()
    fun setIntent(uri: String) = engine?.setIntent(uri)
    fun click(a: String, b: String, c: String?) = engine?.click(a, b, c ?: "")

    /**
     * Перенести камеру движка в точку (переход «тайлы → карта с телефона» на том же месте).
     * У движка нет «setCamera»: geo:-интент открывает карточку места с камерой на точке, её закрываем.
     */
    fun showPlace(lat: Double, lon: Double) {
        engine?.setIntent("geo:$lat,$lon")
        main.postDelayed({ if (engine?.screen?.second == "ObjectInfoPage") click("ObjectInfoPage", "Back", null) }, 2500)
    }
    fun useSurface(surface: android.view.Surface?) { engine?.externalSurface = surface; engine?.recenter() }

    fun onAck(@Suppress("UNUSED_PARAMETER") seq: Int) {
        synchronized(lock) { if (inFlight > 0) inFlight-- }
        pump()
    }

    // ------------------------------------------------------------------ CarEngine.Listener

    private var lastFrameAt = 0L

    override fun onFrame(bitmap: Bitmap, gid: Int, settled: Boolean) {
        crashRetries = 0
        lastFrameAt = SystemClock.elapsedRealtime()
        lastFrame = bitmap
        lastFrameCam = readCam()
        main.post { uiListeners.forEach { it.onFrame(bitmap) } }
        scheduleSettle()
        // Кадр посреди анимации жеста не шлём: часы держат прогноз на старом кадре
        if (!settled) return
        lastFrameGid = gid
        if (watchNode == null) return
        synchronized(lock) { pending = bitmap; pendingGid = gid; pendingCam = lastFrameCam }
        pump()
    }

    // Камера движка (пишет libbcroute в процессе движка, только в пропатченном 2GIS): "lat,lon,zoom,tilt,bearing".
    // Едет вместе с кадром — часы по ней рисуют поверх кадра свою линию маршрута и стрелку.
    @Volatile private var lastFrameCam: String? = null
    private var pendingCam: String? = null
    private val camFile by lazy { java.io.File(filesDir, "bcroute/cam") }
    private fun readCam(): String? = try {
        camFile.takeIf { it.exists() }?.readText()?.trim()?.substringAfter(',')?.takeIf { it.count { c -> c == ',' } == 4 }
    } catch (_: Throwable) { null }

    /** Движок затих — повторяем последний кадр (чётко и с актуальным id жеста, если жест ничего не поменял). */
    private fun scheduleSettle() { main.removeCallbacks(settle); main.postDelayed(settle, 150) }

    override fun onYield() {
        main.post {
            yielded = true
            engine?.stop(); engine = null
            lastFrame = null
            onStatus(YIELD_TEXT)
            stopSelf()
        }
    }

    private var crashRetries = 0
    private var lastParams: Intent? = null

    override fun onEngineCrash(text: String) {
        main.post {
            engine?.stop(); engine = null
            // Частый случай: предыдущий процесс движка ещё не успел завершиться — пробуем ещё раз
            if (crashRetries++ < 1 && lastParams != null) {
                onStatus("Перезапускаю движок 2GIS…")
                main.postDelayed({ lastParams?.let { onStartCommand(it, 0, 0) } }, 4000)
                return@post
            }
            yielded = true
            onStatus("2GIS не запустился: $text\nНажмите, чтобы повторить")
            stopSelf()
        }
    }

    override fun onStatus(text: String) {
        main.post { uiListeners.forEach { it.onStatus(text) } }
        watchNode?.let { send(it, RenderProtocol.STATUS, text.toByteArray()) }
    }

    override fun onTrip(json: String) {
        main.post { uiListeners.forEach { it.onTrip(json) } }
        watchNode?.let { send(it, RenderProtocol.TRIP, json.toByteArray()) }
    }

    // ------------------------------------------------------------------ отправка кадров

    private val settle: Runnable = Runnable {
        val b = lastFrame ?: return@Runnable
        val sync = engine?.sync
        // Ждём, пока движок дорисует все переданные жесты (он рисует с задержкой и не всегда шлёт кадр)
        if (sync != null && sync.hasPending()) {
            sync.tick(System.nanoTime())?.let { lastFrameGid = it }
            if (sync.hasPending()) { main.removeCallbacks(settleLater); main.postDelayed(settleLater, 120); return@Runnable }
        }
        val left = INTERACTIVE_MS - (SystemClock.elapsedRealtime() - lastActivityAt)
        if (left > 0) { main.removeCallbacks(settleLater); main.postDelayed(settleLater, left + 50) }
        val gid = lastFrameGid
        if (gid == pendingGidSent && lastSentQuality == qualityStill) return@Runnable
        synchronized(lock) { if (pending == null) { pending = b; pendingGid = gid; pendingCam = readCam() ?: lastFrameCam } }
        pump()
    }
    private val settleLater = Runnable { settle.run() }
    @Volatile private var pendingGidSent = 0
    private var pumpPosted = false

    private fun pump() {
        val node = watchNode ?: return
        val bmp: Bitmap
        val mySeq: Int
        val gid: Int
        val cam: String?
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            // Сторож: если подтверждения потерялись — не зависаем навсегда.
            if (inFlight >= MAX_IN_FLIGHT && now - lastSent > 2000) inFlight = 0
            if (inFlight >= MAX_IN_FLIGHT) return
            // Без жестов движок всё равно перерисовывает (пульсирующая позиция, GPS) — шлём редко
            val interactive = now - lastActivityAt < INTERACTIVE_MS
            val wait = 1000L / (if (interactive) maxFps else IDLE_FPS) - (now - lastSent)
            if (wait > 0) {
                if (!pumpPosted) { pumpPosted = true; main.postDelayed({ pumpPosted = false; pump() }, wait) }
                return
            }
            bmp = pending ?: return
            pending = null
            gid = pendingGid
            cam = pendingCam
            pendingGidSent = gid
            inFlight++
            lastSent = now
            mySeq = ++seq
        }
        val q = if (SystemClock.elapsedRealtime() - lastActivityAt < INTERACTIVE_MS) qualityMoving else qualityStill
        lastSentQuality = q
        sender.execute {
            val out = ByteArrayOutputStream(64 * 1024)
            bmp.compress(Bitmap.CompressFormat.JPEG, q, out)
            val bytes = out.toByteArray()
            sentBytes += bytes.size; sentFrames++
            winFrames++; winBytes += bytes.size
            val t = SystemClock.elapsedRealtime()
            if (t - winStart >= 10_000) {
                Log.i(TAG, "10s: $winFrames frames, ${winBytes / 1024} KB (${winBytes / 1024 * 1000 / (t - winStart)} KB/s), q$q")
                winStart = t; winFrames = 0; winBytes = 0
            }
            if (Log.isLoggable("BC_Cam", Log.DEBUG)) Log.d("BC_Cam", "frame $mySeq cam $cam")
            send(node, "${RenderProtocol.FRAME_PREFIX}$mySeq/$gid/${engine?.sync?.limits ?: 0}" + (cam?.let { "/$it" } ?: ""), bytes)
        }
    }

    private fun send(node: String, path: String, data: ByteArray) {
        Wearable.getMessageClient(this).sendMessage(node, path, data)
            .addOnFailureListener { Log.w(TAG, "send $path: $it"); if (path.startsWith(RenderProtocol.FRAME_PREFIX)) onAck(-1) }
    }

    // ------------------------------------------------------------------ foreground

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Трансляция карты", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, RenderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        // Без ссылок на свои ресурсы/активити: этот же код вшивается внутрь 2GIS (модуль render-dgis)
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: Intent()
        val open = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("Карта 2GIS на часах")
            .setContentText("Телефон рисует карту для часов")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Стоп", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }

    companion object {
        private const val TAG = "BC/RenderService"
        private const val CHANNEL = "render"
        private const val NOTIF_ID = 1
        private const val MAX_IN_FLIGHT = 2
        /** Сколько после жеста считаем, что пользователь двигает карту (включая инерцию). */
        private const val INTERACTIVE_MS = 1500L
        private const val IDLE_FPS = 1
        const val ACTION_START = "ru.bettercompanion.render.START"
        private const val WATCH_SILENCE_MS = 20_000L
        const val ACTION_STOP = "ru.bettercompanion.render.STOP"
        const val EXTRA_W = "w"; const val EXTRA_H = "h"; const val EXTRA_DPI = "dpi"
        const val EXTRA_DARK = "dark"; const val EXTRA_FPS = "fps"; const val EXTRA_NODE = "node"
        const val EXTRA_FORCE = "force"
        const val NAV_TEXT = "2GIS ведёт по маршруту на телефоне.\nНажмите, чтобы открыть карту (маршрут прервётся)"
        const val YIELD_TEXT = "2GIS открыт на телефоне.\nНажмите, чтобы показать карту здесь"
        /** Переживает пересоздание сервиса: уступили 2GIS и ждём явного запроса с часов. */
        @Volatile var yielded = false

        @Volatile var instance: RenderService? = null; private set
        val uiListeners = mutableListOf<UiListener>()

        fun start(ctx: Context, w: Int, h: Int, dpi: Int, dark: Boolean, fps: Int, node: String?, force: Boolean = true) {
            val i = Intent(ctx, RenderService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_W, w).putExtra(EXTRA_H, h).putExtra(EXTRA_DPI, dpi)
                .putExtra(EXTRA_DARK, dark).putExtra(EXTRA_FPS, fps).putExtra(EXTRA_NODE, node).putExtra(EXTRA_FORCE, force)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, RenderService::class.java))
    }
}
