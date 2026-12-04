package ru.bettercompanion.render.phone

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import ru.dublgis.car.ICarServiceCallback
import ru.dublgis.car.INavigationService

/**
 * Клиент движка Android Auto из 2GIS (ru.dublgis.car.NavigationService, exported, без проверки вызывающего).
 * Движок рисует карту в наш Surface (ImageReader), жесты передаём как onScroll/onScale/onFling.
 * Все вызовы в движок — синхронные binder-транзакции, поэтому делаем их в отдельном потоке.
 */
class CarEngine(private val ctx: Context, private val listener: Listener) {

    interface Listener {
        /** [gid] — последний жест, который отражён в кадре; [settled] — кадр не «посреди» жеста. */
        fun onFrame(bitmap: Bitmap, gid: Int, settled: Boolean) {}
        fun onTrip(json: String) {}
        fun onStatus(text: String) {}
        fun onNavigation(active: Boolean) {}
        /** Пользователь открыл 2GIS на телефоне — движок надо отпустить. */
        fun onYield() {}
        fun onEngineCrash(text: String) {}
        fun onScreen(template: String, name: String, json: String) {}
    }

    private val thread = HandlerThread("bc-car-engine").apply { start() }
    private val h = Handler(thread.looper)
    private val frameThread = HandlerThread("bc-car-frames").apply { start() }
    private val fh = Handler(frameThread.looper)

    @Volatile private var svc: INavigationService? = null
    private var bound = false
    private var reader: ImageReader? = null
    private var width = 0; private var height = 0; private var dpi = 0
    private var dark = false
    /** Для отладки: рисовать прямо в чужой Surface (SurfaceView), минуя ImageReader. */
    @Volatile var externalSurface: android.view.Surface? = null
    @Volatile var frames = 0; private set

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            Log.i(TAG, "connected to $name")
            val s = INavigationService.Stub.asInterface(binder)
            svc = s
            try { binder.linkToDeath({ status("Движок 2GIS завершился"); svc = null }, 0) } catch (_: Throwable) {}
            h.post { setup(s) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.w(TAG, "disconnected $name")
            svc = null
            status("Движок 2GIS отключился")
        }

        override fun onBindingDied(name: ComponentName) {
            Log.w(TAG, "binding died $name")
            svc = null
            h.post { rebind() }
        }

        override fun onNullBinding(name: ComponentName) = status("2GIS вернул пустой binder")
    }

    fun start(width: Int, height: Int, dpi: Int, dark: Boolean) {
        val same = width == this.width && height == this.height && dpi == this.dpi
        val darkChanged = dark != this.dark
        this.width = width; this.height = height; this.dpi = dpi; this.dark = dark
        if (svc != null) {
            // Повторный START (keep-alive с часов) не должен сбрасывать камеру
            if (!same) h.post { svc?.let { attachSurface(it) } }
            if (darkChanged) setDark(dark)
            return
        }
        if (bound) return
        val i = Intent().setComponent(ComponentName(PKG, CLS))
        bound = try {
            ctx.bindService(i, conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        } catch (t: Throwable) {
            Log.e(TAG, "bind", t); false
        }
        status(if (bound) "Подключаюсь к 2GIS…" else "2GIS не найден или не даёт подключиться")
    }

    private fun rebind() {
        try { ctx.unbindService(conn) } catch (_: Throwable) {}
        bound = false
        start(width, height, dpi, dark)
    }

    private fun setup(s: INavigationService) = call("setup") {
        s.registerCallback(callback)
        s.setCarContext()
        s.carServiceStarted()
        s.carServiceResumed()
        s.setDarkMode(dark)
        attachSurface(s)
        listener.onNavigation(runCatching { s.getIsNavigating() }.getOrDefault(false))
        status("Движок 2GIS подключён")
    }

    private fun attachSurface(s: INavigationService) = call("attachSurface") {
        externalSurface?.let { ext ->
            s.setSurface(true, ext, width, height, dpi)
            val all = Rect(0, 0, width, height)
            s.setVisibleArea(all); s.setStableArea(all)
            Log.i(TAG, "external surface ${width}x$height@$dpi")
            return@call
        }
        val old = reader
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBX_8888, 3) // движок отдаёт RGBX (0x2)
        r.setOnImageAvailableListener({ onImage(it) }, fh)
        reader = r
        if (old != null) s.setSurface(false, old.surface, 0, 0, 0)
        s.setSurface(true, r.surface, width, height, dpi)
        val all = Rect(0, 0, width, height)
        s.setVisibleArea(all)
        s.setStableArea(all)
        old?.close()
        Log.i(TAG, "surface ${width}x$height@$dpi")
    }

    private var lastFrameLog = 0L

    private fun onImage(r: ImageReader) {
        // Как acquireLatestImage, но запоминаем время каждого кадра — нужно GestureSync
        var img: android.media.Image? = null
        try {
            while (true) {
                val next = r.acquireNextImage() ?: break
                img?.let { prevImageTs = it.timestamp; it.close() }
                img = next
            }
        } catch (t: Throwable) { if (img == null) Log.w(TAG, "acquire: $t") }
        if (img == null) return
        if (frames == 0) Log.i(TAG, "first image ${img.width}x${img.height} fmt=${img.format}")
        try {
            val plane = img.planes[0]
            val pxStride = plane.pixelStride
            val rowPx = plane.rowStride / pxStride
            val full = Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            full.setHasAlpha(false) // X-байт не альфа
            val bmp = if (rowPx == img.width) full else Bitmap.createBitmap(full, 0, 0, img.width, img.height)
            val sig = IntArray(256) { i -> bmp.getPixel((i % 16) * bmp.width / 16 + 3, (i / 16) * bmp.height / 16 + 3) }
            val diff = prevSig?.let { p -> sig.indices.count { p[it] != sig[it] } } ?: -1
            prevSig = sig
            val gid = sync.frame(img.timestamp, prevImageTs, diff)
            if (BuildConfig.DEBUG && Log.isLoggable("BC_Frames", Log.DEBUG))
                Log.d("BC_Frames", "img ts=${img.timestamp / 1000000} prev=${prevImageTs / 1000000} gid=$gid diff=$diff lim=${sync.limits}")
            prevImageTs = img.timestamp
            frames++
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameLog > 5000) { lastFrameLog = now; Log.v(TAG, "frames=$frames") }
            listener.onFrame(bmp, gid, true)
        } catch (t: Throwable) {
            Log.e(TAG, "frame", t)
        } finally {
            img.close()
        }
    }

    fun setDark(d: Boolean) { dark = d; h.post { call("dark") { svc?.setDarkMode(d) } } }
    fun scroll(dx: Float, dy: Float, gid: Int = 0) = h.post { call("scroll") { svc?.onScroll(dx, dy) }; done(gid, 0) }
    fun scale(fx: Float, fy: Float, factor: Float, gid: Int = 0) =
        h.post { call("scale") { svc?.onScale(fx, fy, factor) }; done(gid, if (factor > 1f) 1 else if (factor < 1f) -1 else 0) }

    // ---- какой жест уже есть в кадре: см. GestureSync
    val sync = GestureSync()
    private var prevSig: IntArray? = null
    private var prevImageTs = Long.MIN_VALUE

    private fun done(gid: Int, kind: Int) {
        if (gid <= 0) return
        val t = System.nanoTime()
        sync.done(gid, t, kind)
        if (BuildConfig.DEBUG && Log.isLoggable("BC_Frames", Log.DEBUG)) Log.d("BC_Frames", "done gid=$gid ts=${t / 1000000}")
    }

    fun fling(vx: Float, vy: Float) = h.post { call("fling") { svc?.onFling(vx, vy) } }
    fun setIntent(uri: String) = h.post {
        Log.i(TAG, "setIntent svc=$svc")
        call("setIntent") { svc?.setIntent(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri))); Log.i(TAG, "intent $uri") }
    }
    /** «Где я» — кнопка ActionStrip текущего экрана автомобильного UI. */
    fun recenter() = click(screen?.second ?: "StartPage", "WhereAmI", null)

    fun stop() {
        h.post {
            call("stop") {
                svc?.let { s ->
                    reader?.let { s.setSurface(false, it.surface, 0, 0, 0) }
                    s.carServicePaused()
                    s.carServiceStopped()
                }
            }
            reader?.close(); reader = null
            if (bound) try { ctx.unbindService(conn) } catch (_: Throwable) {}
            bound = false; svc = null
            thread.quitSafely(); frameThread.quitSafely()
        }
    }

    private inline fun call(what: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) {
            Log.e(TAG, what, t)
            status("Ошибка движка ($what): ${t.javaClass.simpleName}")
        }
    }

    private fun status(s: String) { Log.i(TAG, "status: $s"); listener.onStatus(s) }

    private val callback = object : ICarServiceCallback.Stub() {
        override fun screenPush(a: String?, b: String?, c: String?) { dump("screenPush $a $b", c); screen(a, b, c) }
        override fun screenInvalidate(a: String?, b: String?, c: String?) { dump("screenInvalidate $a $b", c); screen(a, b, c) }
        override fun screenPop(a: String?) { Log.v(TAG, "screenPop $a") }
        override fun screenPopTo(a: String?) { Log.v(TAG, "screenPopTo $a") }
        override fun screenPopToRoot(a: String?) { Log.v(TAG, "screenPopToRoot $a") }
        override fun screenRemove(a: String?) { Log.v(TAG, "screenRemove $a") }
        override fun startNavigation() { Log.i(TAG, "startNavigation"); listener.onNavigation(true) }
        override fun stopNavigation() { Log.i(TAG, "stopNavigation"); listener.onNavigation(false) }
        override fun showToast(text: String?, long: Boolean) { Log.i(TAG, "toast $text"); text?.let { listener.onStatus(it) } }
        override fun showAlertOrToast(text: String?) { Log.i(TAG, "alertOrToast $text") }
        override fun showAlert(text: String?) { Log.i(TAG, "alert $text") }
        override fun showCloseButtonAlert(text: String?) { Log.i(TAG, "closeAlert $text") }
        override fun hideAlert(id: Int) {}
        override fun callNumber(n: String?) {}
        override fun crashMessage(a: String?, b: String?) { Log.e(TAG, "crash $a $b"); listener.onEngineCrash(b ?: a ?: "") }
        override fun updateTrip(json: String?) { Log.v(TAG, "trip ${json?.take(500)}"); json?.let { listener.onTrip(it) } }
        override fun getDensity(): Float = dpi / 160f
        override fun putBitmapFromRemote(key: String?, data: ByteArray?) { Log.v(TAG, "bitmap $key ${data?.size}") }
        override fun continueCarMessage() { Log.i(TAG, "continueCarMessage: main 2GIS wants to run"); listener.onYield() }
        override fun finishCarApp() { Log.w(TAG, "finishCarApp"); status("2GIS закрыл сеанс") }
    }

    /** Текущий экран автомобильного UI 2GIS: (шаблон, имя, JSON). */
    @Volatile var screen: Triple<String, String, String>? = null; private set

    private fun screen(a: String?, b: String?, c: String?) {
        if (a != null && b != null && c != null) screen = Triple(a, b, c)
        listener.onScreen(a ?: "", b ?: "", c ?: "")
    }

    private fun dump(head: String, json: String?) {
        Log.v(TAG, "$head (${json?.length ?: 0})")
        if (BuildConfig.DEBUG && json != null) json.chunked(3000).forEach { Log.v(TAG_DUMP, it) }
    }

    /** Нажатие элемента шаблона (как Android Auto): clicked(screen, item, extra). */
    fun click(a: String, b: String, c: String?) = h.post { call("clicked") { svc?.clicked(a, b, c); Log.i(TAG, "clicked $a $b $c") } }

    companion object {
        private const val TAG = "BC/CarEngine"
        private const val TAG_DUMP = "BC_Screen"
        const val PKG = "ru.dublgis.dgismobile"
        const val CLS = "ru.dublgis.car.NavigationService"
    }
}
