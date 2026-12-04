package ru.bettercompanion.render.phone

import android.Manifest
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Проверка движка без часов: кадры 454×454 на экране телефона, жесты — прямо в движок. */
class DebugActivity : Activity(), RenderService.UiListener {

    private lateinit var image: ImageView
    private lateinit var status: TextView
    private var frames = 0
    private var dark = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; setPadding(16, 16, 16, 16) }
        root.addView(status)
        val frame = FrameLayout(this)
        image = ImageView(this).apply { setBackgroundColor(Color.DKGRAY); scaleType = ImageView.ScaleType.FIT_CENTER }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun btn(t: String, f: () -> Unit) = bar.addView(Button(this).apply { text = t; minWidth = 0; minimumWidth = 0; setOnClickListener { f() } }, LinearLayout.LayoutParams(0, -2, 1f))
        btn("Старт") { RenderService.start(this, SIZE, SIZE, 320, dark, 15, null) }
        btn("+") { RenderService.instance?.scale(SIZE / 2f, SIZE / 2f, 1.5f) }
        btn("−") { RenderService.instance?.scale(SIZE / 2f, SIZE / 2f, 1 / 1.5f) }
        btn("◎") { RenderService.instance?.recenter() }
        btn("☾") { dark = !dark; RenderService.start(this, SIZE, SIZE, 320, dark, 15, null) }
        btn("SV") {
            val sv = android.view.SurfaceView(this)
            sv.holder.setFixedSize(SIZE, SIZE)
            sv.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(h: android.view.SurfaceHolder) { RenderService.instance?.useSurface(h.surface) }
                override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) {}
                override fun surfaceDestroyed(h: android.view.SurfaceHolder) { RenderService.instance?.useSurface(null) }
            })
            frame.addView(sv, FrameLayout.LayoutParams(SIZE, SIZE, Gravity.CENTER))
        }
        btn("Стоп") { RenderService.stop(this) }
        btn("🔔") { startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        root.addView(bar)
        setContentView(root)

        // Жесты в координатах кадра
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                val k = toFrame(); RenderService.instance?.scroll(dx * k, dy * k); return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val k = toFrame(); RenderService.instance?.fling(vx * k, vy * k); return true
            }
        })
        val sd = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val k = toFrame(); RenderService.instance?.scale(d.focusX * k, d.focusY * k, d.scaleFactor); return true
            }
        })
        image.setOnTouchListener { _, e -> sd.onTouchEvent(e); if (!sd.isInProgress) gd.onTouchEvent(e); true }

        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        val uri = intent.getStringExtra("uri")
        android.util.Log.i("BC/Debug", "onNewIntent uri=$uri service=${RenderService.instance}")
        uri?.let { RenderService.instance?.setIntent(it) }
        intent.getStringExtra("scroll")?.split(',')?.let { RenderService.instance?.scroll(it[0].toFloat(), it[1].toFloat()) }
        if (intent.getBooleanExtra("recenter", false)) RenderService.instance?.recenter()
        if (intent.hasExtra("scale")) RenderService.instance?.scale(227f, 227f, intent.getFloatExtra("scale", 1f), intent.getIntExtra("gid", 0))
        intent.getStringExtra("click")?.split('|')?.let { p -> RenderService.instance?.click(p[0], p.getOrElse(1) { "" }, p.getOrNull(2)) }
    }

    private fun toFrame() = SIZE.toFloat() / minOf(image.width, image.height).coerceAtLeast(1)

    override fun onStart() {
        super.onStart(); RenderService.uiListeners += this
        if (!DgisNotificationWatcher.hasAccess(this))
            status.text = "Дайте доступ к уведомлениям (🔔), чтобы часы не прерывали навигацию 2GIS"
    }
    override fun onStop() { RenderService.uiListeners -= this; super.onStop() }

    override fun onFrame(bitmap: Bitmap) {
        image.setImageBitmap(bitmap); frames++
        if (frames % 10 == 0) status.text = "кадров: $frames"
    }

    override fun onStatus(text: String) { status.text = text }
    override fun onTrip(json: String) { status.text = json.take(200) }

    companion object { private const val SIZE = 454 }
}
