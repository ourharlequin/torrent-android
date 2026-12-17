package app.torrent.client

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import androidx.core.graphics.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private lateinit var strings: Context
fun initStrings(c: Context) { strings = c }

/** Localized string that can also be used outside composables. */
fun str(@StringRes id: Int, vararg args: Any?): String = strings.getString(id, *args)

fun size(b: Long): String {
    val units = listOf(R.string.unit_b, R.string.unit_kb, R.string.unit_mb, R.string.unit_gb, R.string.unit_tb)
    var v = b.toDouble()
    var i = 0
    while (v >= 1000 && i < units.lastIndex) { v /= 1024; i++ }
    val digits = when { i == 0 || v >= 100 -> 0; i == 1 || v >= 10 -> 1; else -> 2 }
    return String.format(Locale.getDefault(), "%.${digits}f %s", v, str(units[i]))
}

fun speed(b: Long) = str(R.string.per_second,
    if (b in 1_048_576L..104_857_599L) String.format(Locale.getDefault(), "%.1f %s", b / 1048576.0, str(R.string.unit_mb))
    else size(b))
fun percent(p: Float) = "${(p * 100).toInt()}%"

fun eta(sec: Long): String = when {
    sec < 0 || sec > 100L * 86400 -> "∞"
    sec < 60 -> str(R.string.eta_s, sec)
    sec < 600 -> str(R.string.eta_ms, sec / 60, sec % 60)
    sec < 3600 -> str(R.string.eta_m, sec / 60)
    sec < 86400 -> str(R.string.eta_hm, sec / 3600, sec % 3600 / 60)
    else -> str(R.string.eta_dh, sec / 86400, sec % 86400 / 3600)
}

fun openFile(c: Context, path: String) {
    val f = File(path)
    if (!f.exists()) { Toast.makeText(c, str(R.string.file_missing), Toast.LENGTH_SHORT).show(); return }
    val ext = f.extension.lowercase()
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?: if (isVideo(path)) "video/*" else "application/octet-stream"
    try {
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", f.canonicalFile)
        c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(c, str(R.string.no_app, ext), Toast.LENGTH_SHORT).show()
    } catch (e: IllegalArgumentException) {
        Log.e("Util", "open $path", e)
        Toast.makeText(c, str(R.string.open_failed), Toast.LENGTH_SHORT).show()
    }
}

/** Path of the folder chosen in the system picker, or null if it is not regular storage. */
fun treeToPath(c: Context, tree: Uri): String? {
    if (tree.authority != "com.android.externalstorage.documents") return null
    val (volume, rel) = DocumentsContract.getTreeDocumentId(tree).split(':', limit = 2)
        .let { it[0] to it.getOrElse(1) { "" } }
    val sm = c.getSystemService(StorageManager::class.java)
    val root = sm.storageVolumes.find {
        if (volume == "primary") it.isPrimary else it.uuid.equals(volume, true)
    }?.directory ?: return null
    return if (rel.isEmpty()) root.path else "${root.path}/$rel"
}

/** Thumbnails: a video frame, taken before the download finishes when possible. */
object Thumbs {
    private lateinit var dir: File
    private val memory = ConcurrentHashMap<String, Bitmap>()
    private val tried = ConcurrentHashMap<String, Int>()
    private val lock = Mutex()

    fun init(c: Context) { dir = File(c.cacheDir, "thumbs").apply { mkdirs() } }

    fun forget(key: String) {
        memory.remove(key); tried.remove(key); File(dir, "$key.jpg").delete()
    }

    fun cached(key: String): Bitmap? = memory[key]

    /** Progress stage: a new attempt is made only when the next stage is reached. */
    fun stage(t: Torrent) = when {
        t.video == null || t.phase == Phase.Checking -> 0
        t.finished -> 5
        t.progress > .6f -> 4
        t.progress > .3f -> 3
        t.progress > .1f -> 2
        t.progress > .02f -> 1
        else -> 0
    }

    suspend fun load(t: Torrent): Bitmap? = withContext(Dispatchers.IO) {
        memory[t.key]?.let { return@withContext it }
        val f = File(dir, "${t.key}.jpg")
        if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { memory[t.key] = it; return@withContext it }
        val stage = stage(t)
        val path = t.video
        if (stage == 0 || path == null || (tried[t.key] ?: 0) >= stage) return@withContext null
        lock.withLock {
            tried[t.key] = stage
            grab(path, t.finished)?.also { b ->
                f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                memory[t.key] = b
            }
        }
    }

    private fun grab(path: String, whole: Boolean): Bitmap? = try {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(path)
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val times = (if (whole) listOf(ms / 10, ms / 4, ms / 2) else listOf(15_000L, 8_000L, 3_000L))
                .filter { it <= ms }.ifEmpty { listOf(0L) }
            times.firstNotNullOfOrNull { at ->
                r.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
                    ?.takeIf { !flat(it) }
            }
        }
    } catch (e: Exception) {
        Log.d("Thumbs", "no frame yet: ${e.message}"); null
    }

    /** A black or single-color frame makes a poor thumbnail. */
    private fun flat(b: Bitmap): Boolean {
        var min = 255; var max = 0
        for (i in 1..12) for (j in 1..12) {
            val p = b[b.width * i / 13, b.height * j / 13]
            val g = ((p shr 16 and 255) + (p shr 8 and 255) + (p and 255)) / 3
            min = minOf(min, g); max = maxOf(max, g)
        }
        return max - min < 24
    }
}
