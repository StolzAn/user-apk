package com.mycinema

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/*
 * Фоновая музыка.
 *
 * Песни лежат в GitHub: <owner>/<repo>/music/ (файлы mp3) (те же owner/repo/branch, что и у каталога).
 *  - Админская часть (телефон): кнопка «+ Музыка» — загрузка и удаление песен.
 *  - Телевизор: скачивает песни в память приложения и играет их по кругу, в алфавитном порядке
 *    имён файлов (хотите свой порядок — назовите «01 - ...», «02 - ...»). Конец списка — снова первая песня.
 *  - Телевизору токен не нужен: репозиторий публичный, список берётся через публичный API.
 */

const val MUSIC_DIR_IN_REPO = "music"
private const val MUSIC_MAX_BYTES = 25L * 1024 * 1024 // лимит на один файл при загрузке с телефона
private val MUSIC_EXT = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac")

private val MuGold = Color(0xFFE0AE68)
private val MuPanel = Color(0xFF211116)
private val MuText = Color(0xFFF7EDE8)
private val MuMuted = Color(0xFFB9A5A5)
private val MuBurgundy = Color(0xFF741D32)
private val MuDanger = Color(0xFFFF6B6B)

// ---------------------------------------------------------------------------------------------
// Плеер
// ---------------------------------------------------------------------------------------------

/**
 * Проигрывает локальные файлы по кругу: 1 → 2 → … → N → 1 → … без остановки.
 * Все методы вызывать с главного потока.
 */
class MusicPlayer(private val volume: Float = 0.30f) {
    private var player: MediaPlayer? = null
    private var prepared = false
    private var files: List<File> = emptyList()
    private var index = 0
    private var wanted = false      // «должна играть» (пользователь включил, видео не идёт, приложение на экране)
    private var failStreak = 0

    /** Обновить список песен. Если текущая песня осталась в списке — она доиграет без перебоя. */
    fun setTracks(newFiles: List<File>) {
        val current = files.getOrNull(index)
        files = newFiles
        if (newFiles.isEmpty()) {
            releasePlayer()
            index = 0
            return
        }
        val keep = current?.let { c -> newFiles.indexOfFirst { it.path == c.path } } ?: -1
        if (keep >= 0 && player != null) {
            index = keep
            return
        }
        index = 0
        failStreak = 0
        if (wanted) playCurrent()
    }

    /** true — играть, false — пауза (с сохранением позиции). */
    fun setActive(active: Boolean) {
        wanted = active
        val p = player
        if (active) {
            if (files.isEmpty()) return
            if (p == null) playCurrent()
            else if (prepared && !p.isPlaying) runCatching { p.start() }
        } else {
            if (p != null && prepared && p.isPlaying) runCatching { p.pause() }
        }
    }

    fun release() {
        wanted = false
        releasePlayer()
    }

    private fun playCurrent() {
        releasePlayer()
        val file = files.getOrNull(index) ?: return
        val p = MediaPlayer()
        player = p
        prepared = false
        try {
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            p.setDataSource(file.absolutePath)
            p.setVolume(volume, volume)
            p.setOnPreparedListener {
                prepared = true
                failStreak = 0
                if (wanted) it.start()
            }
            p.setOnCompletionListener { playNext() }
            p.setOnErrorListener { _, _, _ ->
                onTrackFailed()
                true
            }
            p.prepareAsync()
        } catch (e: Exception) {
            onTrackFailed()
        }
    }

    private fun playNext() {
        if (files.isEmpty()) return
        index = (index + 1) % files.size   // после последней — снова первая (бесконечный круг)
        playCurrent()
    }

    private fun onTrackFailed() {
        failStreak++
        if (failStreak >= files.size) {
            // все песни подряд не открылись — не крутимся впустую
            releasePlayer()
        } else {
            playNext()
        }
    }

    private fun releasePlayer() {
        player?.let { runCatching { it.release() } }
        player = null
        prepared = false
    }
}

// ---------------------------------------------------------------------------------------------
// Синхронизация с GitHub
// ---------------------------------------------------------------------------------------------

private class RemoteTrack(val name: String, val sha: String, val size: Long, val downloadUrl: String)

private fun musicDir(context: Context): File = File(context.filesDir, "music").apply { mkdirs() }

private fun sortedByName(files: List<File>): List<File> =
    files.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

private fun isMusicName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in MUSIC_EXT

/** Песни, уже скачанные на устройство (работает без интернета). */
fun loadCachedMusic(context: Context): List<File> =
    sortedByName(musicDir(context).listFiles()?.filter { it.isFile && isMusicName(it.name) }.orEmpty())

private fun ghPathEncode(path: String): String =
    path.trim('/').split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

private fun ghContentsUrl(cfg: GitHubConfig, path: String, withRef: Boolean = false): String {
    val base = "https://api.github.com/repos/${cfg.owner.trim()}/${cfg.repo.trim()}/contents/${ghPathEncode(path)}"
    return if (withRef) "$base?ref=${URLEncoder.encode(cfg.branch.trim().ifBlank { "main" }, "UTF-8")}&t=${System.currentTimeMillis()}" else base
}

private fun openGh(url: String, method: String, token: String, timeout: Int = 15000): HttpURLConnection =
    (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        setRequestProperty("Accept", "application/vnd.github+json")
        if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer ${token.trim()}")
        connectTimeout = timeout
        readTimeout = timeout
    }

/** Список песен в папке music репозитория. Нет папки — пустой список. Ошибка сети — исключение. */
private fun listRemoteMusic(cfg: GitHubConfig): List<RemoteTrack> {
    val conn = openGh(ghContentsUrl(cfg, MUSIC_DIR_IN_REPO, withRef = true), "GET", cfg.token)
    val code = conn.responseCode
    if (code == 404) return emptyList()
    if (code !in 200..299) throw IllegalStateException("GitHub: HTTP $code")
    val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
    val out = ArrayList<RemoteTrack>()
    for (i in 0 until arr.length()) {
        val o = arr.getJSONObject(i)
        val name = o.optString("name")
        if (o.optString("type") != "file" || !isMusicName(name)) continue
        out.add(RemoteTrack(name, o.optString("sha"), o.optLong("size"), o.optString("download_url")))
    }
    return out.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}

/**
 * Подтягивает песни из GitHub на устройство: новые скачивает, изменённые перекачивает,
 * удалённые из репозитория удаляет с устройства. Возвращает актуальный список файлов
 * или null, если связь с GitHub не удалась (тогда играют уже скачанные).
 */
suspend fun syncMusicFromGitHub(context: Context, cfg: GitHubConfig): List<File>? = withContext(Dispatchers.IO) {
    val remote = try {
        listRemoteMusic(cfg)
    } catch (e: Exception) {
        return@withContext null
    }
    val dir = musicDir(context)
    val meta = context.getSharedPreferences("mycinema_music", Context.MODE_PRIVATE)

    // удалённые из репозитория — убираем с устройства
    val remoteNames = remote.map { it.name }.toSet()
    dir.listFiles()?.forEach { f ->
        if (f.isFile && (f.name !in remoteNames)) {
            f.delete()
            meta.edit().remove("sha:${f.name}").apply()
        }
    }

    for (t in remote) {
        val local = File(dir, t.name)
        val upToDate = local.exists() && local.length() > 0 && meta.getString("sha:${t.name}", null) == t.sha
        if (upToDate) continue
        val tmp = File(dir, "${t.name}.part")
        try {
            val conn = (URL(t.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
            }
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (local.exists()) local.delete()
            if (tmp.renameTo(local)) meta.edit().putString("sha:${t.name}", t.sha).apply()
        } catch (e: Exception) {
            tmp.delete() // эту песню пропускаем, остальные продолжаем качать
        }
    }
    dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
    loadCachedMusic(context)
}

// ---------------------------------------------------------------------------------------------
// Админка: добавление / удаление песен в GitHub
// ---------------------------------------------------------------------------------------------

private fun safeMusicFileName(raw: String): String {
    val cleaned = raw.replace(Regex("""[\\/:*?"<>|#%]"""), "_").trim().ifBlank { "song.mp3" }
    return if (isMusicName(cleaned)) cleaned else "$cleaned.mp3"
}

private fun queryDisplayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }

private fun queryFileSize(context: Context, uri: Uri): Long =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
    } ?: -1L

private fun uploadMusicToGitHub(cfg: GitHubConfig, fileName: String, bytes: ByteArray) {
    val path = "$MUSIC_DIR_IN_REPO/$fileName"
    val url = ghContentsUrl(cfg, path)
    val existingSha = remoteSha(cfg, path)
    val payload = JSONObject().apply {
        put("message", "Add music: $fileName")
        put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        put("branch", cfg.branch.trim().ifBlank { "main" })
        if (existingSha != null) put("sha", existingSha)
    }.toString().toByteArray(Charsets.UTF_8)

    val conn = openGh(url, "PUT", cfg.token, timeout = 90000).apply {
        doOutput = true
        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        setFixedLengthStreamingMode(payload.size)
    }
    conn.outputStream.use { it.write(payload) }
    if (conn.responseCode !in 200..299) {
        val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP ${conn.responseCode}"
        throw IllegalStateException(err)
    }
}

private fun remoteSha(cfg: GitHubConfig, path: String): String? {
    val conn = openGh(ghContentsUrl(cfg, path, withRef = true), "GET", cfg.token)
    if (conn.responseCode != 200) return null
    return JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optString("sha").takeIf { it.isNotBlank() }
}

private fun deleteMusicFromGitHub(cfg: GitHubConfig, fileName: String) {
    val path = "$MUSIC_DIR_IN_REPO/$fileName"
    val sha = remoteSha(cfg, path) ?: return
    val payload = JSONObject().apply {
        put("message", "Remove music: $fileName")
        put("sha", sha)
        put("branch", cfg.branch.trim().ifBlank { "main" })
    }.toString().toByteArray(Charsets.UTF_8)

    val conn = openGh(ghContentsUrl(cfg, path), "DELETE", cfg.token).apply {
        doOutput = true
        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        setFixedLengthStreamingMode(payload.size)
    }
    conn.outputStream.use { it.write(payload) }
    if (conn.responseCode !in 200..299) {
        val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP ${conn.responseCode}"
        throw IllegalStateException(err)
    }
}

private fun formatSize(bytes: Long): String =
    if (bytes >= 1024 * 1024) String.format("%.1f МБ", bytes / 1024f / 1024f) else "${bytes / 1024} КБ"

/** Окно «Музыка»: список песен из GitHub, добавление (можно сразу несколько) и удаление. */
@Composable
internal fun MusicManagerDialog(
    cfg: GitHubConfig,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var names by remember { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var dirty by remember { mutableStateOf(false) }

    suspend fun reload() {
        loading = true
        try {
            names = withContext(Dispatchers.IO) { listRemoteMusic(cfg).map { it.name to it.size } }
        } catch (e: Exception) {
            message = "Не удалось получить список: ${e.localizedMessage ?: "нет сети"}"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            var ok = 0
            val problems = mutableListOf<String>()
            uris.forEachIndexed { i, uri ->
                val name = safeMusicFileName(queryDisplayName(context, uri) ?: "song_${System.currentTimeMillis()}.mp3")
                message = "Загрузка ${i + 1} из ${uris.size}: $name"
                try {
                    withContext(Dispatchers.IO) {
                        val size = queryFileSize(context, uri)
                        if (size > MUSIC_MAX_BYTES) throw IllegalStateException("файл больше 25 МБ")
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IllegalStateException("не удалось прочитать файл")
                        if (bytes.size > MUSIC_MAX_BYTES) throw IllegalStateException("файл больше 25 МБ")
                        uploadMusicToGitHub(cfg, name, bytes)
                    }
                    ok++
                } catch (e: Exception) {
                    problems.add("$name — ${e.localizedMessage ?: "ошибка"}")
                }
            }
            if (ok > 0) dirty = true
            message = buildString {
                append("Добавлено песен: $ok")
                if (problems.isNotEmpty()) append("\nНе загрузились: ${problems.joinToString("; ")}")
            }
            reload()
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) { if (dirty) onChanged(); onDismiss() } },
        title = { Text("♪ Музыка для фона", color = MuGold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Песни хранятся в GitHub (папка music) и сами подтягиваются на телевизор. " +
                        "Играют по порядку имён файлов, после последней — снова первая.",
                    color = MuMuted,
                    fontSize = 12.sp
                )
                if (!cfg.isValid) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MuPanel).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Для загрузки нужен токен GitHub.", color = MuGold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = onOpenSettings) { Text("Настроить") }
                    }
                }
                Button(
                    onClick = { picker.launch("audio/*") },
                    enabled = cfg.isValid && !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MuBurgundy, contentColor = MuGold),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("+ Добавить песни", fontWeight = FontWeight.SemiBold)
                }
                message?.let { Text(it, color = MuGold, fontSize = 12.sp) }

                when {
                    loading -> Text("Загрузка списка...", color = MuMuted, fontSize = 13.sp)
                    names.isEmpty() -> Text("Пока нет ни одной песни.", color = MuMuted, fontSize = 13.sp)
                    else -> LazyColumn(
                        modifier = Modifier.heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(names, key = { it.first }) { (name, size) ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MuPanel).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(name, color = MuText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(formatSize(size), color = MuMuted, fontSize = 11.sp)
                                }
                                Spacer(Modifier.width(6.dp))
                                if (confirmDelete == name) {
                                    TextButton(
                                        enabled = !busy,
                                        onClick = {
                                            confirmDelete = null
                                            scope.launch {
                                                busy = true
                                                message = "Удаление: $name"
                                                try {
                                                    withContext(Dispatchers.IO) { deleteMusicFromGitHub(cfg, name) }
                                                    dirty = true
                                                    message = "Удалено: $name"
                                                } catch (e: Exception) {
                                                    message = "Ошибка удаления: ${e.localizedMessage ?: "ошибка"}"
                                                }
                                                reload()
                                                busy = false
                                            }
                                        }
                                    ) { Text("Удалить?", color = MuDanger, fontSize = 12.sp) }
                                    TextButton(onClick = { confirmDelete = null }) { Text("Нет", fontSize = 12.sp) }
                                } else {
                                    TextButton(enabled = cfg.isValid && !busy, onClick = { confirmDelete = name }) {
                                        Text("✕", color = MuDanger, fontSize = 14.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { if (dirty) onChanged(); onDismiss() }, enabled = !busy) { Text("Готово") }
        }
    )
}
