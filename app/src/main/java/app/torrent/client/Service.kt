package app.torrent.client

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("progress", "Ход загрузки", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel("done", "Загрузка завершена", NotificationManager.IMPORTANCE_DEFAULT))
        Thumbs.init(this)
        Engine.start(this)
        CoroutineScope(Dispatchers.Default).launch {
            Engine.completed.collect { (key, name) ->
                nm.notify(key.hashCode(), NotificationCompat.Builder(this@App, "done")
                    .setSmallIcon(R.drawable.ic_download)
                    .setContentTitle("Загрузка завершена")
                    .setContentText(name)
                    .setAutoCancel(true)
                    .setContentIntent(openApp(this@App, key))
                    .build())
            }
        }
    }
}

fun openApp(c: Context, key: String? = null): PendingIntent = PendingIntent.getActivity(
    c, key.hashCode(),
    Intent(c, MainActivity::class.java).putExtra("key", key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

/**
 * Движок запускается в [App]; здесь только ждём восстановления списка и поднимаем сервис,
 * пока система разрешает старт из фона.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val list = withTimeoutOrNull(9000) { Engine.torrents.filterNotNull().first() }
                if (list.orEmpty().any { !it.stopped }) TorrentService.ensure(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Держит процесс живым, пока есть что качать или раздавать. */
class TorrentService : Service() {
    private val scope = MainScope()
    private lateinit var cpu: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock
    private var stopping: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        cpu = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "torrent:download").apply { setReferenceCounted(false) }
        wifi = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "torrent:download").apply { setReferenceCounted(false) }
        scope.launch { Engine.torrents.filterNotNull().collect(::update) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(ID, build("Запуск…", "", -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: IllegalStateException) {
            Log.w("Service", "foreground not allowed", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == PAUSE) Engine.pauseAll()
        Engine.torrents.value?.let(::update)
        return START_STICKY
    }

    private fun update(list: List<Torrent>) {
        val active = list.filter { !it.stopped }
        if (active.isEmpty()) {
            release()
            // Небольшая задержка, чтобы не гасить сервис между паузой и продолжением.
            if (stopping == null) stopping = scope.launch { delay(2000); Engine.saveAll(); stopSelf() }
            return
        }
        stopping?.cancel()
        stopping = null
        val work = active.filter { it.working }
        if (work.isNotEmpty()) {
            if (!cpu.isHeld) cpu.acquire()
            if (!wifi.isHeld) wifi.acquire()
        } else release()

        val down = active.sumOf { it.down.toLong() }
        val up = active.sumOf { it.up.toLong() }
        val speed = "↓ ${speed(down)}   ↑ ${speed(up)}"
        val n = when {
            work.size == 1 -> build(work[0].name, "${percent(work[0].progress)} · $speed", (work[0].progress * 100).toInt())
            work.size > 1 -> {
                val size = work.sumOf { it.size }
                val p = if (size > 0) work.sumOf { it.done } * 100 / size else 0
                build("Загружается: ${work.size}", "$p% · $speed", p.toInt())
            }
            active.any { it.phase == Phase.Waiting } -> build("Ожидание Wi-Fi", "Загрузки продолжатся сами", -1)
            active.any { it.phase == Phase.Seeding } ->
                build("Раздаётся: ${active.count { it.phase == Phase.Seeding }}", speed, -1)
            else -> build("В очереди: ${active.size}", "", -1)
        }
        getSystemService(NotificationManager::class.java).notify(ID, n)
    }

    private fun build(title: String, text: String, progress: Int): Notification =
        NotificationCompat.Builder(this, "progress")
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(this))
            .apply { if (progress >= 0) setProgress(100, progress, false) }
            .addAction(R.drawable.ic_pause, "Приостановить все", PendingIntent.getService(this, 1,
                Intent(this, TorrentService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE))
            .build()

    private fun release() {
        if (cpu.isHeld) cpu.release()
        if (wifi.isHeld) wifi.release()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        release()
        super.onDestroy()
    }

    companion object {
        private const val ID = 1
        private const val PAUSE = "pause"
        @Volatile private var running = false

        fun ensure(c: Context) {
            if (running) return
            try {
                c.startForegroundService(Intent(c, TorrentService::class.java))
                running = true
            } catch (e: IllegalStateException) {
                // Приложение в фоне: система не даёт стартовать сервис, попробуем на следующем опросе.
                Log.w("Service", "start denied: ${e.message}")
            }
        }
    }
}
