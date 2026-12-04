package ru.bettercompanion.render.phone

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject
import ru.bettercompanion.render.common.RenderProtocol as P
import java.io.ByteArrayOutputStream

/**
 * Пересылает на часы навигацию основного 2GIS, читая его уведомление (канал appBackgroundNavigationChannel, id 13):
 * текст «150 m / Some place», прогресс, иконку манёвра (largeIcon) и тексты из его custom-разметки (ETA и т.п.).
 * Так часам не нужен переподписанный 2GIS — работает со стоковым из Google Play.
 */
object NavRelay {
    private const val TAG = "BC/NavRelay"
    private var lastJson = ""
    private var lastIconHash = 0
    private var lastIcon: ByteArray? = null

    fun isNav(sbn: StatusBarNotification) =
        sbn.packageName == "ru.dublgis.dgismobile" && (sbn.notification.channelId ?: "").startsWith("appBackgroundNavigation")

    fun onPosted(ctx: Context, sbn: StatusBarNotification) {
        val n = sbn.notification
        val ex = n.extras
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val progress = ex.getInt(Notification.EXTRA_PROGRESS, -1)
        // Тот же канал использует и движок Android Auto («Running in Android Auto mode»): это не маршрут
        if (title.contains("Android Auto") || text.contains("Android Auto") || (text.isBlank() && progress <= 0)) {
            onRemoved(ctx); return
        }
        val extra = remoteTexts(ctx, n).filter { it.isNotBlank() && !text.contains(it) && it != title }
        val json = JSONObject().put("active", true).put("text", text).put("title", title)
            .put("progress", progress).put("extra", JSONArray(extra)).toString()
        val icon = (n.getLargeIcon()?.loadDrawable(ctx) as? BitmapDrawable)?.bitmap
        if (icon != null) {
            val h = icon.width * 31 + icon.height + sample(icon)
            if (h != lastIconHash) {
                lastIconHash = h
                lastIcon = ByteArrayOutputStream().also { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                send(ctx, P.NAV_ICON, lastIcon!!)
            }
        }
        if (json != lastJson) { lastJson = json; send(ctx, P.NAV, json.toByteArray()) }
    }

    fun onRemoved(ctx: Context) {
        if (lastJson.isEmpty()) return
        lastJson = ""; lastIconHash = 0; lastIcon = null
        send(ctx, P.NAV, """{"active":false}""".toByteArray())
    }

    /** Часы открылись — повторить текущее состояние. */
    fun resend(ctx: Context, node: String) {
        val m = Wearable.getMessageClient(ctx)
        lastIcon?.let { m.sendMessage(node, P.NAV_ICON, it) }
        m.sendMessage(node, P.NAV, (lastJson.ifEmpty { """{"active":false}""" }).toByteArray())
    }

    private fun sample(b: Bitmap): Int {
        var h = 0
        for (i in 0 until 16) h = h * 31 + b.getPixel((i % 4) * b.width / 4 + b.width / 8, (i / 4) * b.height / 4 + b.height / 8)
        return h
    }

    /** Тексты из custom-разметки уведомления (там время в пути, время прибытия). */
    @Suppress("DEPRECATION")
    private fun remoteTexts(ctx: Context, n: Notification): List<String> = try {
        val rv = n.bigContentView ?: n.contentView ?: return emptyList()
        val v = rv.apply(ctx, FrameLayout(ctx))
        val out = ArrayList<String>()
        fun walk(x: View) {
            if (x is TextView && x.visibility == View.VISIBLE) x.text?.toString()?.trim()?.let { if (it.isNotEmpty()) out += it }
            if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i))
        }
        walk(v); out.distinct()
    } catch (t: Throwable) {
        Log.v(TAG, "remote views: $t"); emptyList()
    }

    private fun send(ctx: Context, path: String, data: ByteArray) {
        val app = ctx.applicationContext
        Wearable.getCapabilityClient(app).getCapability(P.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { info ->
                for (node in info.nodes) Wearable.getMessageClient(app).sendMessage(node.id, path, data)
                Log.v(TAG, "→ $path ${data.size} B to ${info.nodes.size} node(s)")
            }
            .addOnFailureListener { Log.w(TAG, "capability: $it") }
    }
}
