package app.torrent.client

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Environment
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.ErrorCode
import org.libtorrent4j.InfoHash
import org.libtorrent4j.PeerInfo
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TcpEndpoint
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.load_torrent_limits
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class Phase { Metadata, Checking, Downloading, Queued, Waiting, Paused, Seeding, Done, Error }

data class Torrent(
    val key: String,
    val name: String,
    val phase: Phase,
    val finished: Boolean,
    val progress: Float,
    val done: Long,
    val size: Long,
    val down: Int,
    val up: Int,
    val eta: Long,
    val peers: Int,
    val seeds: Int,
    val uploaded: Long,
    val savePath: String,
    val fileCount: Int,
    val sequential: Boolean,
    val error: String?,
    val addedAt: Long,
    val video: String?,
) {
    /** Stopped by the user, so the button should offer to resume. */
    val stopped get() = phase == Phase.Paused || phase == Phase.Done || phase == Phase.Error
    val working get() = phase == Phase.Metadata || phase == Phase.Checking || phase == Phase.Downloading
}

data class FileRow(val index: Int, val path: String, val size: Long, val done: Long, val wanted: Boolean) {
    val name get() = path.substringAfterLast('/')
    val complete get() = done >= size
}

data class FileMeta(val index: Int, val path: String, val size: Long)

/** A torrent that was opened but not yet confirmed for download. */
data class Pending(val source: String, val isMagnet: Boolean, val name: String, val files: List<FileMeta>)

val VIDEO_EXT = setOf("mkv", "mp4", "avi", "mov", "m4v", "webm", "ts", "m2ts", "wmv", "mpg", "mpeg", "3gp", "flv")
fun isVideo(path: String) = path.substringAfterLast('.', "").lowercase() in VIDEO_EXT

/**
 * Wrapper around libtorrent. All session access goes through the single [exec] thread,
 * so native calls never block the UI.
 */
object Engine {
    private const val TAG = "Engine"

    private class Entry(val key: String, val handle: TorrentHandle) {
        var files: List<FileMeta>? = null
    }

    val torrents = MutableStateFlow<List<Torrent>?>(null)
    val files = MutableStateFlow<List<FileRow>>(emptyList())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Key and name of torrents that have just finished, for notifications. */
    val completed = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16)

    private val exec = Executors.newSingleThreadScheduledExecutor { Thread(it, "engine") }
    private val entries = LinkedHashMap<String, Entry>()
    private lateinit var app: Context
    private lateinit var resumeDir: File
    private lateinit var stateFile: File
    lateinit var prefs: SharedPreferences
        private set

    private val sm = SessionManager()
    private lateinit var session: SessionHandle
    private var detailKey: String? = null
    /** The magnet shown in the add sheet: its link and a temporary torrent that downloads no files. */
    private var probe: Pair<String, TorrentHandle>? = null
    /** The same [Pending], once its file list is known. */
    val resolved = MutableStateFlow<Pending?>(null)
    /** A magnet link whose torrent is already in the list. */
    val duplicate = MutableStateFlow<String?>(null)
    private var onWifi = false
    private var network: Network? = null
    private var held = false
    private var ticks = 0
    private var started = false

    // ---- settings ----
    val defaultFolder: String
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Torrent").path
    var folder: String
        get() = prefs.getString("folder", null) ?: defaultFolder
        set(v) = prefs.edit().putString("folder", v).apply()
    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi", false)
        set(v) { prefs.edit().putBoolean("wifi", v).apply(); post { applyNetwork() } }
    var seed: Boolean
        get() = prefs.getBoolean("seed", true)
        set(v) { prefs.edit().putBoolean("seed", v).apply(); post { if (!v) stopSeeding() } }
    /** Limits in KB/s, 0 means unlimited. */
    var downLimit: Int
        get() = prefs.getInt("down", 0)
        set(v) { prefs.edit().putInt("down", v).apply(); post { sm.applySettings(settings()) } }
    var upLimit: Int
        get() = prefs.getInt("up", 0)
        set(v) { prefs.edit().putInt("up", v).apply(); post { sm.applySettings(settings()) } }
    var maxActive: Int
        get() = prefs.getInt("active", 5)
        set(v) { prefs.edit().putInt("active", v).apply(); post { sm.applySettings(settings()) } }

    private fun post(block: () -> Unit) = exec.execute {
        try { block() } catch (e: Throwable) { Log.e(TAG, "engine task failed", e) }
    }

    fun start(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        resumeDir = File(app.filesDir, "resume").apply { mkdirs() }
        stateFile = File(app.filesDir, "session.dat")
        post {
            waitForStorage()
            sm.addListener(listener)
            val params = try {
                if (stateFile.exists()) SessionParams(stateFile.readBytes()) else SessionParams()
            } catch (e: Exception) {
                Log.w(TAG, "bad session state", e); SessionParams()
            }
            params.settings = settings()
            sm.start(params)
            session = SessionHandle(sm.swig())
            watchNetwork()
            restore()
            poll()
        }
        exec.scheduleWithFixedDelay({
            try { poll() } catch (e: Throwable) { Log.e(TAG, "poll failed", e) }
        }, 1, 1, TimeUnit.SECONDS)
    }

    /** Right after boot the shared storage may not be mounted yet. */
    private fun waitForStorage() {
        repeat(60) {
            if (Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED) return
            Thread.sleep(500)
        }
    }

    private fun settings() = SettingsPack()
        .downloadRateLimit(downLimit * 1024)
        .uploadRateLimit(upLimit * 1024)
        .activeDownloads(maxActive)
        .activeSeeds(5)
        .activeLimit(maxActive + 15)
        .connectionsLimit(200)
        .setBoolean(settings_pack.bool_types.dont_count_slow_torrents.swigValue(), true)

    // ---- restore and save ----
    private fun restore() {
        for (f in resumeDir.listFiles().orEmpty()) {
            if (f.extension != "resume") continue
            try {
                val ec = error_code()
                val p = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
                if (ec.failed()) { Log.w(TAG, "resume ${f.name}: ${ec.message()}"); continue }
                attach(AddTorrentParams(p))
            } catch (e: Exception) {
                Log.e(TAG, "restore ${f.name}", e)
            }
        }
    }

    private fun keyOf(h: InfoHash) = (if (h.hasV1()) h.getV1() else h.getBest()).toHex()

    private fun attach(p: AddTorrentParams): Entry? {
        val key = keyOf(p.infoHashes)
        entries[key]?.let { return null }
        val ec = ErrorCode(error_code())
        val h = session.addTorrent(p, ec)
        if (ec.isError || !h.isValid) {
            messages.tryEmit(str(R.string.add_failed, ec.message))
            return null
        }
        return Entry(key, h).also { entries[key] = it }
    }

    private fun save(e: Entry) {
        if (e.handle.isValid) e.handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
    }

    private fun write(target: File, data: ByteArray) {
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(data)
        tmp.renameTo(target)
    }

    fun saveAll() = post {
        entries.values.forEach { if (it.handle.needSaveResumeData()) save(it) }
        sm.saveState()?.let { write(stateFile, it) }
    }

    private val listener = object : AlertListener {
        override fun types(): IntArray? = intArrayOf(
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.TORRENT_PAUSED.swig(),
            AlertType.TORRENT_CHECKED.swig(),
        )

        // Called on the libtorrent thread; alert data is only valid until this method returns.
        override fun alert(a: Alert<*>) {
            try {
                val h = (a as TorrentAlert<*>).handle()
                val type = a.type()
                if (type == AlertType.SAVE_RESUME_DATA) {
                    val p = (a as SaveResumeDataAlert).params()
                    val key = keyOf(p.infoHashes)
                    val data = AddTorrentParams.writeResumeDataBuf(p)
                    post { if (key in entries) write(File(resumeDir, "$key.resume"), data) }
                    return
                }
                post {
                    if (type == AlertType.METADATA_RECEIVED && probe?.second == h) { resolveProbe(); return@post }
                    val e = entries.values.find { it.handle == h } ?: return@post
                    when (type) {
                        AlertType.METADATA_RECEIVED -> { preview(e); save(e) }
                        AlertType.TORRENT_FINISHED -> finished(e)
                        else -> save(e)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "alert", t)
            }
        }
    }

    private fun finished(e: Entry) {
        val s = e.handle.status()
        // This also fires after a restart, so only report torrents that finished just now.
        val marker = File(resumeDir, "${e.key}.done")
        if (!marker.exists() && s.totalWanted() > 0) {
            marker.createNewFile()
            completed.tryEmit(e.key to e.handle.name)
            val base = e.handle.savePath()
            val paths = fileList(e).map { "$base/${it.path}" }.filter { File(it).exists() }
            MediaScannerConnection.scanFile(app, paths.toTypedArray(), null, null)
            if (!seed) halt(e)
        }
        save(e)
    }

    private fun stopSeeding() = entries.values.forEach { if (it.handle.status().isFinished) halt(it) }

    // ---- network ----
    private fun watchNetwork() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) = post {
                onWifi = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                if (network != null && network != n) sm.reopenNetworkSockets()
                network = n
                applyNetwork()
            }
            override fun onLost(n: Network) = post {
                if (network == n) { onWifi = false; applyNetwork() }
            }
        })
        applyNetwork()
    }

    private fun applyNetwork() {
        held = wifiOnly && !onWifi
        // Compare with the session itself rather than our own flag: the two can diverge.
        if (sm.isPaused == held) return
        Log.i(TAG, "session paused=${!held} -> $held")
        if (held) sm.pause() else sm.resume()
    }

    // ---- adding ----
    /** Parses a .torrent file. Do not call on the main thread. */
    fun parseFile(bytes: ByteArray): Pending? {
        val f = File.createTempFile("open", ".torrent", app.cacheDir)
        f.writeBytes(bytes)
        val p = load(f.path)
        if (p == null) { f.delete(); return null }
        val ti = p.torrentInfo
        return Pending(f.path, false, ti.name(), listFiles(ti))
    }

    private fun load(path: String): AddTorrentParams? = try {
        val ec = error_code()
        val raw = libtorrent.load_torrent_file(path, ec, load_torrent_limits())
        if (ec.failed()) null else AddTorrentParams(raw).takeIf { it.torrentInfo?.isValid == true }
    } catch (e: Exception) {
        Log.w(TAG, "load $path", e); null
    }

    fun parseMagnet(text: String): Pending? {
        val t = text.trim()
        val uri = when {
            t.startsWith("magnet:", true) -> t
            t.matches(Regex("[0-9a-fA-F]{40}")) -> "magnet:?xt=urn:btih:$t"
            else -> Regex("magnet:\\?\\S+", RegexOption.IGNORE_CASE).find(t)?.value ?: return null
        }
        return try {
            val p = AddTorrentParams.parseMagnetUri(uri)
            Pending(uri, true, p.name.ifBlank { keyOf(p.infoHashes) }, emptyList())
        } catch (e: Exception) {
            Log.w(TAG, "magnet", e); null
        }
    }

    fun discard(p: Pending) { if (p.isMagnet) post { dropProbe(p.source) } else File(p.source).delete() }

    /** Asks peers for a magnet link's file list without downloading anything. */
    fun lookUp(p: Pending) = post {
        probe?.let { dropProbe(it.first) }
        val params = AddTorrentParams.parseMagnetUri(p.source)
        if (keyOf(params.infoHashes) in entries) { duplicate.value = p.source; return@post }
        params.savePath = app.cacheDir.path
        params.flags = params.flags.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
            .and_(TorrentFlags.AUTO_MANAGED.inv()).and_(TorrentFlags.PAUSED.inv())
        val ec = ErrorCode(error_code())
        val h = session.addTorrent(params, ec)
        if (ec.isError || !h.isValid) Log.w(TAG, "probe: ${ec.message}") else probe = p.source to h
    }

    private fun resolveProbe() {
        val (source, h) = probe ?: return
        val ti = h.torrentFile()?.takeIf { it.isValid } ?: return
        resolved.value = Pending(source, true, ti.name(), listFiles(ti))
    }

    private fun dropProbe(source: String) {
        val (s, h) = probe ?: return
        if (s != source) return
        probe = null
        resolved.value = null
        sm.remove(h, SessionHandle.DELETE_PARTFILE)
    }

    /** [wanted] holds the selected file indexes; if the list is not known yet, everything is downloaded. */
    fun add(p: Pending, dir: String, wanted: Set<Int>) = post {
        val params = if (p.isMagnet) AddTorrentParams.parseMagnetUri(p.source) else load(p.source) ?: return@post
        if (p.isMagnet) {
            // Hand over what was already found to the real torrent: metadata and peer addresses.
            probe?.takeIf { it.first == p.source }?.second?.let { h ->
                if (p.files.isNotEmpty()) h.torrentFile()?.let { params.torrentInfo = it }
                params.peers(h.peerInfo().mapNotNull(::endpoint))
            }
            dropProbe(p.source)
        } else File(p.source).delete()
        if (!File(dir).isDirectory && !File(dir).mkdirs()) {
            messages.tryEmit(str(R.string.no_folder_access, dir))
            return@post
        }
        if (keyOf(params.infoHashes) in entries) {
            messages.tryEmit(str(R.string.already_added))
            return@post
        }
        params.savePath = dir
        if (p.files.isNotEmpty() && wanted.size < p.files.size) {
            params.filePriorities(Array(params.torrentInfo.numFiles()) {
                if (it in wanted) Priority.DEFAULT else Priority.IGNORE
            })
        }
        val e = attach(params) ?: return@post
        if (p.files.isNotEmpty()) preview(e)
        save(e)
        poll()
    }

    private fun endpoint(i: PeerInfo): TcpEndpoint? = try {
        val ip = i.ip()
        TcpEndpoint(ip.substringBeforeLast(':').trim('[', ']'), ip.substringAfterLast(':').toInt())
    } catch (e: Exception) { null }

    // ---- control ----
    private fun halt(e: Entry) {
        e.handle.unsetFlags(TorrentFlags.AUTO_MANAGED)
        e.handle.pause()
    }

    private fun resume(e: Entry) {
        val s = e.handle.status()
        if (s.errorCode().isError) {
            e.handle.swig().clear_error()
            e.handle.forceRecheck()
        }
        e.handle.setFlags(TorrentFlags.AUTO_MANAGED)
        e.handle.resume()
    }

    fun setRunning(keys: Collection<String>, on: Boolean) = post {
        keys.mapNotNull { entries[it] }.forEach { if (on) resume(it) else halt(it) }
        poll()
    }

    fun pauseAll() = post { entries.values.forEach(::halt); poll() }

    fun remove(keys: Collection<String>, withFiles: Boolean) = post {
        for (k in keys) {
            val e = entries.remove(k) ?: continue
            sm.remove(e.handle, if (withFiles) SessionHandle.DELETE_FILES else SessionHandle.DELETE_PARTFILE)
            listOf("resume", "done").forEach { File(resumeDir, "$k.$it").delete() }
            Thumbs.forget(k)
        }
        poll()
    }

    fun setWanted(key: String, index: Int, on: Boolean) = post {
        val e = entries[key] ?: return@post
        e.handle.filePriority(index, if (on) Priority.DEFAULT else Priority.IGNORE)
        if (on) File(resumeDir, "$key.done").delete()
        save(e)
        poll()
    }

    fun setSequential(key: String, on: Boolean) = post {
        val h = entries[key]?.handle ?: return@post
        if (on) h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) else h.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        poll()
    }

    fun recheck(key: String) = post { entries[key]?.handle?.forceRecheck() }

    fun magnets(keys: Collection<String>, done: (String) -> Unit) = post {
        done(keys.mapNotNull { entries[it]?.handle?.makeMagnetUri() }.joinToString("\n\n"))
    }

    fun watchFiles(key: String?) = post {
        detailKey = key
        files.value = emptyList()
        poll()
    }

    // ---- state polling ----
    private fun listFiles(ti: TorrentInfo): List<FileMeta> {
        val fs = ti.files()
        return (0 until fs.numFiles()).filter { !fs.padFileAt(it) }
            .map { FileMeta(it, fs.filePath(it), fs.fileSize(it)) }
    }

    private fun fileList(e: Entry): List<FileMeta> = e.files
        ?: e.handle.torrentFile()?.takeIf { it.isValid }?.let { ti -> listFiles(ti).also { e.files = it } }
        ?: emptyList()

    /** Fetch the start and end of a video first: needed for the thumbnail and for early playback. */
    private fun preview(e: Entry) {
        val ti = e.handle.torrentFile() ?: return
        val main = mainVideo(e) ?: return
        if (e.handle.status().isFinished) return
        fun range(from: Long, len: Long) {
            val first = ti.mapFile(main.index, from, 0).piece()
            val last = ti.mapFile(main.index, (from + len - 1).coerceAtMost(main.size - 1), 0).piece()
            for (i in first..last) if (e.handle.piecePriority(i) != Priority.IGNORE) {
                e.handle.piecePriority(i, Priority.TOP_PRIORITY)
            }
        }
        range(0, maxOf(8L shl 20, main.size / 100))
        range((main.size - (2L shl 20)).coerceAtLeast(0), 2L shl 20)
    }

    private fun mainVideo(e: Entry) = fileList(e).filter { isVideo(it.path) && it.size > 0 }.maxByOrNull { it.size }

    private fun poll() {
        applyNetwork()
        val list = entries.values.filter { it.handle.isValid }.map(::snapshot)
        torrents.value = list.sortedByDescending { it.addedAt }

        detailKey?.let { k ->
            val e = entries[k] ?: return@let
            val meta = fileList(e)
            if (meta.isNotEmpty()) {
                val progress = e.handle.fileProgress(TorrentHandle.PIECE_GRANULARITY)
                val prio = e.handle.filePriorities()
                files.value = meta.map {
                    FileRow(it.index, it.path, it.size, progress.getOrElse(it.index) { 0 },
                        prio.getOrNull(it.index) != Priority.IGNORE)
                }
            }
        }

        if (list.any { !it.stopped }) TorrentService.ensure(app)
        if (++ticks % 30 == 0) entries.values.forEach { if (it.handle.needSaveResumeData()) save(it) }
        if (ticks % 300 == 0) sm.saveState()?.let { write(stateFile, it) }
    }

    private fun snapshot(e: Entry): Torrent {
        val s = e.handle.status()
        val flags = s.flags()
        val paused = flags.and_(TorrentFlags.PAUSED).non_zero()
        val auto = flags.and_(TorrentFlags.AUTO_MANAGED).non_zero()
        val failed = s.errorCode().isError
        val phase = when {
            failed -> Phase.Error
            paused && !auto -> if (s.isFinished) Phase.Done else Phase.Paused
            held -> Phase.Waiting
            s.state() == TorrentStatus.State.CHECKING_FILES ||
                s.state() == TorrentStatus.State.CHECKING_RESUME_DATA -> Phase.Checking
            s.isFinished -> Phase.Seeding
            paused -> Phase.Queued
            !s.hasMetadata() -> Phase.Metadata
            else -> Phase.Downloading
        }
        val files = if (s.hasMetadata()) fileList(e) else emptyList()
        val done = s.totalWantedDone()
        val size = s.totalWanted()
        val rate = s.downloadPayloadRate()
        val path = e.handle.savePath()
        return Torrent(
            key = e.key,
            name = e.handle.name.orEmpty().ifBlank { e.key },
            phase = phase,
            finished = s.isFinished && phase != Phase.Checking && phase != Phase.Error,
            progress = if (phase == Phase.Checking) s.progress() else if (size > 0) done.toFloat() / size else 0f,
            done = done,
            size = size,
            down = rate,
            up = s.uploadPayloadRate(),
            eta = if (rate > 0) (size - done) / rate else -1,
            peers = s.numPeers(),
            seeds = s.numSeeds(),
            uploaded = s.allTimeUpload(),
            savePath = path,
            fileCount = files.size,
            sequential = flags.and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero(),
            error = if (failed) s.errorCode().message else null,
            addedAt = s.addedTime(),
            video = mainVideo(e)?.let { "$path/${it.path}" },
        )
    }
}
