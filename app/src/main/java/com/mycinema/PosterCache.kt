package com.mycinema

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Загрузка постеров: кэш в памяти (ограниченный), кэш на диске (ограниченный),
 * уменьшение картинки при декодировании, не больше 3 одновременных загрузок.
 * Ключ кэша — полный URL. Поэтому при смене постера в каталоге должен меняться URL
 * (приложение добавляет ?v=время при загрузке нового файла).
 */
object PosterCache {
    private const val REQ_WIDTH = 480
    private const val MAX_DOWNLOAD = 6 * 1024 * 1024
    private const val MAX_DISK = 60L * 1024 * 1024

    private val memory = object : LruCache<String, Bitmap>(memoryBudget()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val gate = Semaphore(3)
    private val pruned = AtomicBoolean(false)

    private fun memoryBudget(): Int {
        val max = Runtime.getRuntime().maxMemory()
        return (max / 10).coerceIn(8L * 1024 * 1024, 40L * 1024 * 1024).toInt()
    }

    /** Мгновенно, без сети: есть ли картинка уже в памяти. */
    fun peek(url: String): Bitmap? = if (url.isBlank()) null else memory.get(url)

    suspend fun load(context: Context, url: String): Bitmap? {
        if (url.isBlank()) return null
        memory.get(url)?.let { return it }
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                memory.get(url)?.let { return@withPermit it }
                val dir = File(appContext.cacheDir, "posters").apply { mkdirs() }
                if (pruned.compareAndSet(false, true)) prune(dir)

                val file = File(dir, keyFor(url))
                var bytes: ByteArray? = if (file.exists()) runCatching { file.readBytes() }.getOrNull() else null
                if (bytes != null) {
                    file.setLastModified(System.currentTimeMillis())
                } else {
                    bytes = download(url) ?: return@withPermit null
                    runCatching { file.writeBytes(bytes) }
                }
                val bmp = decode(bytes, REQ_WIDTH)
                if (bmp == null) {
                    file.delete()
                } else {
                    memory.put(url, bmp)
                }
                bmp
            }
        }
    }

    /** Декодирование картинки из Uri с уменьшением (чтобы не держать 12-мегапиксельное фото целиком). */
    fun decodeUri(context: Context, uri: Uri, reqWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSizeFor(bounds.outWidth, reqWidth) }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun sampleSizeFor(width: Int, req: Int): Int {
        var s = 1
        while (width / (s * 2) >= req) s *= 2
        return s
    }

    private fun decode(bytes: ByteArray, reqWidth: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return@runCatching null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSizeFor(bounds.outWidth, reqWidth) }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()

    private fun download(url: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_DOWNLOAD) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun keyFor(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Чистим диск, если кэш вырос больше лимита: удаляем самые давно использованные файлы. */
    private fun prune(dir: File) {
        val files = dir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK) return
        for (f in files.sortedBy { it.lastModified() }) {
            total -= f.length()
            f.delete()
            if (total <= MAX_DISK * 3 / 4) break
        }
    }
}
