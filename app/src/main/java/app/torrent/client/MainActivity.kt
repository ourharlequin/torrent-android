package app.torrent.client

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object List : Screen
    data object Settings : Screen
    data class Detail(val key: String) : Screen
}

class MainActivity : ComponentActivity() {
    var screen by mutableStateOf<Screen>(Screen.List)
    var pending by mutableStateOf<Pending?>(null)
    var folder by mutableStateOf("")
    var batteryFree by mutableStateOf(true)
    private var wantedFolder: String? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::openUri) }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@registerForActivityResult
        val path = treeToPath(this, uri)
        if (path == null) { toast("Эта папка не поддерживается"); return@registerForActivityResult }
        if (Environment.isExternalStorageManager()) useFolder(path) else {
            wantedFolder = path
            toast("Для своей папки нужен доступ ко всем файлам")
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        folder = Engine.folder
        if (savedInstanceState == null) handle(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { Engine.messages.collect(::toast) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Engine.duplicate.collect { source ->
                    if (source == null) return@collect
                    if (pending?.source == source) { pending = null; toast("Этот торрент уже есть в списке") }
                    Engine.duplicate.value = null
                }
            }
        }
        setContent { AppUi(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        batteryFree = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        wantedFolder?.let {
            if (Environment.isExternalStorageManager()) useFolder(it)
            wantedFolder = null
        }
    }

    override fun onStop() {
        super.onStop()
        Engine.saveAll()
    }

    override fun onDestroy() {
        if (isFinishing) cancelPending()
        super.onDestroy()
    }

    private fun handle(i: Intent) {
        i.getStringExtra("key")?.let { screen = Screen.Detail(it); return }
        when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let { if (it.scheme.equals("magnet", true)) openText(it.toString()) else openUri(it) }
            Intent.ACTION_SEND -> {
                val stream = i.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                if (stream != null) openUri(stream) else i.getStringExtra(Intent.EXTRA_TEXT)?.let(::openText)
            }
        }
    }

    fun openText(text: String): Boolean {
        val p = Engine.parseMagnet(text)
        if (p == null) toast("Это не magnet-ссылка") else show(p)
        return p != null
    }

    private fun openUri(uri: Uri) {
        lifecycleScope.launch {
            val p = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { s ->
                        val bytes = s.readNBytes(MAX_TORRENT + 1)
                        if (bytes.size > MAX_TORRENT) null else Engine.parseFile(bytes)
                    }
                } catch (e: Exception) {
                    Log.w("Main", "open $uri", e); null
                }
            }
            if (p == null) toast("Это не торрент-файл или он повреждён") else show(p)
        }
    }

    private fun show(p: Pending) {
        pending?.let(Engine::discard)
        pending = p
        if (p.isMagnet) Engine.lookUp(p)
    }

    fun confirm(p: Pending, wanted: Set<Int>) {
        pending = null
        screen = Screen.List
        if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        Engine.add(p, folder, wanted)
    }

    fun cancelPending() { pending?.let(Engine::discard); pending = null }
    fun chooseFile() = pickFile.launch(arrayOf("*/*"))
    fun chooseFolder() = pickTree.launch(null)
    fun resetFolder() = useFolder(Engine.defaultFolder)
    private fun useFolder(path: String) { Engine.folder = path; folder = path }

    fun clipboardMagnet(): String = getSystemService(ClipboardManager::class.java).primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        ?.takeIf { it.startsWith("magnet:", true) } ?: ""

    @android.annotation.SuppressLint("BatteryLife")
    fun freeBattery() = startActivity(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

    fun share(keys: Collection<String>) = Engine.magnets(keys) { text ->
        runOnUiThread {
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private companion object { const val MAX_TORRENT = 32 shl 20 }
}
