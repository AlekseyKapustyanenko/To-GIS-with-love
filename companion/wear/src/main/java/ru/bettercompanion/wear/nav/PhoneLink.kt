package ru.bettercompanion.wear.nav

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable

/** Отправка сообщений на телефон (узел, от которого пришло последнее сообщение, иначе — все nearby-узлы). */
object PhoneLink {
    private const val TAG = "BC/PhoneLink"

    @Volatile var peerId: String? = null

    fun send(context: Context, path: String, data: ByteArray = ByteArray(0)) {
        val client = Wearable.getMessageClient(context.applicationContext)
        val peer = peerId
        if (peer != null) {
            client.sendMessage(peer, path, data)
                .addOnFailureListener { Log.w(TAG, "send $path → $peer failed: $it") }
            return
        }
        Wearable.getNodeClient(context.applicationContext).connectedNodes
            .addOnSuccessListener { nodes ->
                val targets = nodes.filter { it.isNearby }.ifEmpty { nodes }
                if (targets.isEmpty()) Log.w(TAG, "send $path: no connected nodes")
                for (n in targets) client.sendMessage(n.id, path, data)
            }
            .addOnFailureListener { Log.w(TAG, "connectedNodes failed: $it") }
    }

    fun send(context: Context, path: String, text: String) = send(context, path, text.toByteArray())

    /** Попросить 2GIS прислать текущий манёвр (так делает и оригинальный компаньон при старте). */
    fun requestState(context: Context) {
        send(context, Protocol.API_VERSION_REQUEST)
        send(context, Protocol.REPEAT)
    }
}
