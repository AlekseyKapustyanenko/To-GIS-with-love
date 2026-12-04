package ru.bettercompanion.wear.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Растровые тайлы 2GIS: память (LRU) → диск → сеть.
 * Загрузка LIFO: последние запрошенные (то, что сейчас на экране) грузятся первыми.
 */
class TileCache(context: Context) {

    /** 512×512 retina-тайлы (`ts=online_hd`) или 256×256. */
    @Volatile var hd: Boolean = true

    private val memory = object : LruCache<Long, Bitmap>(MEMORY_BYTES) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }
    private val diskDir = File(context.cacheDir, "tiles").apply { mkdirs() }
    private val pending = ConcurrentHashMap.newKeySet<Long>()
    private val failedAt = ConcurrentHashMap<Long, Long>()
    private val listeners = mutableListOf<() -> Unit>()

    private val executor = ThreadPoolExecutor(
        3, 3, 30, TimeUnit.SECONDS,
        object : LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable) = offerFirst(e) // LIFO
        }
    )

    /** Фоновая предзагрузка на диск (для офлайна): один поток, FIFO, уступает видимым тайлам. */
    private val prefetchExecutor = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingDeque())
    private val prefetchQueued = ConcurrentHashMap.newKeySet<Long>()
    @Volatile private var prefetchPausedUntil = 0L
    @Volatile var prefetched = 0; private set
    /** Последняя удачная / неудачная загрузка тайла — признак «есть ли сеть» для гибрида. */
    @Volatile var lastNetOkAt = 0L; private set
    @Volatile var lastNetFailAt = 0L; private set
    /**
     * Сеть, похоже, недоступна: последняя попытка загрузки неудачная. Без срока давности — иначе через минуту
     * без новых попыток гибрид решит, что сеть вернулась, и начнёт прыгать между режимами; повторные
     * попытки (не чаще RETRY_MS на тайл) сами сбросят признак, когда загрузка пройдёт.
     */
    fun looksOffline() = lastNetFailAt > lastNetOkAt

    init {
        executor.execute { trimDisk() }
    }

    private fun file(z: Int, x: Int, y: Int) = File(diskDir, "${if (hd) "hd" else "sd"}/$z/$x/$y.png")

    /** Есть ли тайл на диске (т.е. будет доступен без сети). */
    fun onDisk(z: Int, x: Int, y: Int) = file(z, x, y).exists()

    fun prefetchQueueSize() = prefetchQueued.size

    /** Поставить тайл в очередь предзагрузки на диск (без декодирования). */
    fun prefetch(z: Int, x: Int, y: Int) {
        val k = key(z, x, y)
        if (prefetchQueued.size > MAX_PREFETCH || !prefetchQueued.add(k)) return
        prefetchExecutor.execute {
            try {
                if (SystemClock.elapsedRealtime() < prefetchPausedUntil) return@execute
                // Видимые тайлы важнее — подождём, пока их очередь разгрузится
                var waited = 0
                while (pending.isNotEmpty() && waited < 5000) { Thread.sleep(100); waited += 100 }
                val f = file(z, x, y)
                if (f.exists()) return@execute
                val bytes = download(z, x, y)
                if (bytes == null) {
                    prefetchPausedUntil = SystemClock.elapsedRealtime() + PREFETCH_PAUSE_MS
                    return@execute
                }
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(f)
                prefetched++
            } catch (t: Throwable) {
                prefetchPausedUntil = SystemClock.elapsedRealtime() + PREFETCH_PAUSE_MS
                Log.v(TAG, "prefetch $z/$x/$y: $t")
            } finally {
                prefetchQueued.remove(k)
            }
        }
    }

    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners += l }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners -= l }

    /** Тайл из памяти или null. Не грузит. */
    fun peek(z: Int, x: Int, y: Int): Bitmap? = memory.get(key(z, x, y))

    /** Поставить в очередь загрузку, если тайла нет в памяти. */
    fun request(z: Int, x: Int, y: Int) {
        val k = key(z, x, y)
        if (memory.get(k) != null || k in pending) return
        if (pending.size > MAX_PENDING) return // кадр всё равно перезапросит
        val failed = failedAt[k]
        if (failed != null && SystemClock.elapsedRealtime() - failed < RETRY_MS) return
        if (!pending.add(k)) return
        executor.execute { load(z, x, y, k) }
    }

    private fun load(z: Int, x: Int, y: Int, k: Long) {
        try {
            val file = file(z, x, y)
            var bmp: Bitmap? = null
            if (file.exists()) {
                bmp = BitmapFactory.decodeFile(file.path)
                if (bmp != null) file.setLastModified(System.currentTimeMillis())
            }
            if (bmp == null) {
                val bytes = download(z, x, y) ?: run {
                    failedAt[k] = SystemClock.elapsedRealtime(); return
                }
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(file)
                bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
            if (bmp != null) {
                memory.put(k, bmp)
                failedAt.remove(k)
                notifyListeners()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "tile $z/$x/$y failed: $t")
            failedAt[k] = SystemClock.elapsedRealtime()
        } finally {
            pending.remove(k)
        }
    }

    private fun download(z: Int, x: Int, y: Int): ByteArray? {
        val host = "tile${(x + y) and 3}.maps.2gis.com"
        val ts = if (hd) "&ts=online_hd" else ""
        val conn = URL("https://$host/tiles?x=$x&y=$y&z=$z&v=1$ts").openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "BetterCompanion/0.1 (Wear OS)")
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        return try {
            val r = if (conn.responseCode != 200) null else conn.inputStream.use { it.readBytes() }
            lastNetOkAt = android.os.SystemClock.elapsedRealtime()
            r
        } catch (t: java.io.IOException) {
            lastNetFailAt = android.os.SystemClock.elapsedRealtime()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun notifyListeners() {
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { it() }
    }

    /** Простейшее ограничение дискового кэша: удаляем самые старые файлы сверх лимита. */
    private fun trimDisk() {
        try {
            val files = diskDir.walkTopDown().filter { it.isFile }.toMutableList()
            var total = files.sumOf { it.length() }
            if (total <= DISK_BYTES) return
            files.sortBy { it.lastModified() }
            for (f in files) {
                if (total <= DISK_BYTES * 8 / 10) break
                total -= f.length()
                f.delete()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "trimDisk: $t")
        }
    }

    companion object {
        private const val TAG = "BC/TileCache"
        private const val MEMORY_BYTES = 48 * 1024 * 1024
        private const val DISK_BYTES = 200L * 1024 * 1024
        private const val MAX_PENDING = 64
        private const val RETRY_MS = 15_000L
        private const val MAX_PREFETCH = 600
        /** После сетевой ошибки предзагрузка молчит (нет сети — не тратим батарею). */
        private const val PREFETCH_PAUSE_MS = 60_000L

        fun key(z: Int, x: Int, y: Int): Long =
            (z.toLong() shl 58) or (x.toLong() shl 29) or y.toLong()
    }
}
