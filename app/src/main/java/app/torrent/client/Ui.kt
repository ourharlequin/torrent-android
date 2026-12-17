package app.torrent.client

import android.os.StatFs
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File

private val Light = lightColorScheme(
    primary = Color(0xFF7346DC), onPrimary = Color.White,
    secondaryContainer = Color(0xFFF1ECFC), onSecondaryContainer = Color(0xFF7346DC),
    background = Color.White, onBackground = Color(0xFF1B1A1F),
    surface = Color.White, onSurface = Color(0xFF1B1A1F), onSurfaceVariant = Color(0xFF66636E),
    surfaceVariant = Color(0xFFF2F0F6), surfaceContainerLow = Color.White,
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFF2F0F6),
    outlineVariant = Color(0xFFE6E3EC), error = Color(0xFFBA1A1A))

private val Dark = darkColorScheme(
    primary = Color(0xFFB59BFA), onPrimary = Color(0xFF25104F),
    secondaryContainer = Color(0xFF2E2740), onSecondaryContainer = Color(0xFFCBB8FF),
    background = Color(0xFF121016), onBackground = Color(0xFFECE9F1),
    surface = Color(0xFF121016), onSurface = Color(0xFFECE9F1), onSurfaceVariant = Color(0xFFA9A4B4),
    surfaceVariant = Color(0xFF2A2732), surfaceContainerLow = Color(0xFF1D1A23),
    surfaceContainer = Color(0xFF211E28), surfaceContainerHigh = Color(0xFF24212B), surfaceContainerHighest = Color(0xFF2A2732),
    outlineVariant = Color(0xFF322E3B), error = Color(0xFFFFB4AB))

@Composable
fun AppUi(a: MainActivity) {
    MaterialTheme(if (isSystemInDarkTheme()) Dark else Light) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            ProvideTextStyle(LocalTextStyle.current.copy(letterSpacing = 0.sp)) {
                val all by Engine.torrents.collectAsStateWithLifecycle()
                when (val s = a.screen) {
                    Screen.List -> ListScreen(a, all)
                    Screen.Settings -> SettingsScreen(a)
                    is Screen.Detail -> DetailScreen(a, s.key, all)
                }
                a.pending?.let { key(it) { AddSheet(a, it) } }
            }
        }
    }
}

// ---------- shared elements ----------

@Composable
private fun Ico(@DrawableRes id: Int, label: String?, tint: Color = LocalContentColor.current, size: Dp = 24.dp) =
    Icon(painterResource(id), label, Modifier.size(size), tint)

@Composable
private fun IcoButton(@DrawableRes id: Int, label: String, tint: Color = LocalContentColor.current, onClick: () -> Unit) =
    IconButton(onClick) { Ico(id, label, tint) }

@Composable
private fun TopBar(title: String, nav: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).padding(start = if (nav == null) 20.dp else 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        nav?.invoke()
        Text(title, Modifier.weight(1f).padding(start = if (nav == null) 0.dp else 8.dp), fontSize = 22.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
private fun Bar(progress: Float, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Box(modifier.height(6.dp).clip(CircleShape).background(c.surfaceVariant)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).clip(CircleShape).background(c.primary))
    }
}

@Composable
private fun Thumb(t: Torrent) {
    val stage = Thumbs.stage(t)
    val bmp by produceState(Thumbs.cached(t.key), t.key, stage) { if (value == null) value = Thumbs.load(t) }
    val shape = RoundedCornerShape(10.dp)
    val b = bmp
    if (b != null) Image(b.asImageBitmap(), null, Modifier.size(56.dp).clip(shape), contentScale = ContentScale.Crop)
    else Box(Modifier.size(56.dp).clip(shape).background(Color(0xFFB392FB)), Alignment.Center) {
        Ico(if (t.fileCount == 1) R.drawable.ic_file else R.drawable.ic_folder, null, Color.White, 30.dp)
    }
}

private fun statusText(t: Torrent) = when (t.phase) {
    Phase.Metadata -> str(R.string.st_metadata)
    Phase.Checking -> str(R.string.st_checking, percent(t.progress))
    Phase.Queued -> str(R.string.st_queued)
    Phase.Waiting -> str(R.string.waiting_wifi)
    Phase.Paused -> str(R.string.st_paused)
    Phase.Seeding -> str(R.string.st_seeding)
    Phase.Done -> str(R.string.completed)
    Phase.Error -> str(R.string.st_error, t.error)
    Phase.Downloading -> if (t.peers == 0) str(R.string.st_peers) else str(R.string.st_downloading)
}

// ---------- list ----------

@Composable
private fun ListScreen(a: MainActivity, all: List<Torrent>?) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var menu by remember { mutableStateOf(false) }
    var magnet by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    val items = all.orEmpty()
    val shown = items.filter { t ->
        (tab == 0 || (tab == 2) == t.finished) && (query.isNullOrBlank() || t.name.contains(query!!.trim(), true))
    }
    val selected = picked.filterTo(HashSet()) { k -> items.any { it.key == k } }
    val selecting = selected.isNotEmpty()

    BackHandler(selecting || query != null) { if (selecting) picked = emptySet() else query = null }

    Column(Modifier.fillMaxSize()) {
        when {
            selecting -> TopBar(str(R.string.n_selected, selected.size),
                nav = { IcoButton(R.drawable.ic_close, str(R.string.clear_selection)) { picked = emptySet() } }) {
                TextButton({ picked = shown.map { it.key }.toSet() }) { Text(str(R.string.select_all), fontSize = 16.sp) }
            }
            query != null -> Row(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IcoButton(R.drawable.ic_back, str(R.string.close_search)) { query = null }
                TextField(query!!, { query = it }, Modifier.weight(1f), placeholder = { Text(str(R.string.search)) }, singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
            }
            else -> TopBar(str(R.string.app_name)) {
                IcoButton(R.drawable.ic_search, str(R.string.search)) { query = "" }
                IcoButton(R.drawable.ic_settings, str(R.string.settings)) { a.screen = Screen.Settings }
                Box {
                    IcoButton(R.drawable.ic_add, str(R.string.add_torrent)) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(str(R.string.open_file)) }, { menu = false; a.chooseFile() },
                            leadingIcon = { Ico(R.drawable.ic_file, null) })
                        DropdownMenuItem({ Text(str(R.string.paste_magnet)) }, { menu = false; magnet = true },
                            leadingIcon = { Ico(R.drawable.ic_link, null) })
                    }
                }
            }
        }

        PrimaryTabRow(tab, containerColor = Color.Transparent) {
            listOf(str(R.string.tab_all), str(R.string.tab_active), str(R.string.completed)).forEachIndexed { i, s ->
                Tab(tab == i, { tab = i }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(s, fontSize = 15.sp, maxLines = 1) })
            }
        }

        if (items.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("${listOf(str(R.string.tab_all), str(R.string.tab_active), str(R.string.completed))[tab]} (${shown.size})", Modifier.weight(1f), fontSize = 14.sp)
            val anyRunning = items.any { !it.stopped }
            FilledTonalButton({ if (anyRunning) Engine.pauseAll() else Engine.setRunning(items.map { it.key }, true) }) {
                Ico(if (anyRunning) R.drawable.ic_pause else R.drawable.ic_play, null, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(if (anyRunning) str(R.string.pause_all) else str(R.string.resume_all))
            }
        }

        Box(Modifier.weight(1f)) {
            when {
                all == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                items.isEmpty() -> Empty(a) { magnet = true }
                shown.isEmpty() -> Text(if (query.isNullOrBlank()) str(R.string.empty_tab) else str(R.string.not_found),
                    Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp, 12.dp, 16.dp,
                        (if (selecting) 96.dp else 16.dp) + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(shown, { it.key }) { t ->
                        fun toggle() { picked = if (t.key in selected) selected - t.key else selected + t.key }
                        TorrentCard(t, selecting, t.key in selected, Modifier.animateItem(),
                            onClick = { if (selecting) toggle() else a.screen = Screen.Detail(t.key) }, onLong = ::toggle)
                    }
                }
            }
            if (selecting) Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ActionPill(R.drawable.ic_pause, str(R.string.pause)) { Engine.setRunning(selected, false); picked = emptySet() }
                ActionPill(R.drawable.ic_play, str(R.string.resume)) { Engine.setRunning(selected, true); picked = emptySet() }
                ActionPill(R.drawable.ic_share, str(R.string.share_magnet)) { a.share(selected) }
                ActionPill(R.drawable.ic_delete, str(R.string.delete)) { deleting = true }
            }
        }
    }

    if (magnet) MagnetDialog(a) { magnet = false }
    if (deleting) DeleteDialog(items.filter { it.key in selected }, { deleting = false }) { picked = emptySet() }
}

@Composable
private fun RowScope.ActionPill(@DrawableRes id: Int, label: String, onClick: () -> Unit) =
    Surface(onClick, Modifier.weight(1f).height(56.dp), shape = CircleShape, shadowElevation = 3.dp,
        color = MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) { Ico(id, label) }
    }

@Composable
private fun Empty(a: MainActivity, onMagnet: () -> Unit) = Column(
    Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    Text(str(R.string.no_downloads), fontSize = 20.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(8.dp))
    Text(str(R.string.empty_hint),
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    Spacer(Modifier.height(24.dp))
    Button(a::chooseFile) { Text(str(R.string.open_file)) }
    TextButton(onMagnet) { Text(str(R.string.paste_magnet)) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TorrentCard(
    t: Torrent, selecting: Boolean, checked: Boolean, modifier: Modifier, onClick: () -> Unit, onLong: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Surface(modifier.fillMaxWidth(), shape = shape, color = c.surfaceContainerLow, shadowElevation = 4.dp) {
        Row(Modifier.combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(start = 12.dp, top = 14.dp, bottom = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumb(t)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!t.finished) Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Bar(t.progress, Modifier.weight(1f))
                    Text(percent(t.progress), Modifier.padding(start = 10.dp), fontSize = 13.sp, color = c.onSurfaceVariant)
                } else Spacer(Modifier.height(4.dp))
                CompositionLocalProvider(LocalContentColor provides c.onSurfaceVariant) { StatusLine(t) }
            }
            if (selecting) Checkbox(checked, { onLong() })
            else IcoButton(if (t.stopped) R.drawable.ic_play else R.drawable.ic_pause,
                if (t.stopped) str(R.string.resume) else str(R.string.pause)) { Engine.setRunning(listOf(t.key), t.stopped) }
        }
    }
}

@Composable
private fun StatusLine(t: Torrent) = Row(verticalAlignment = Alignment.CenterVertically) {
    val c = MaterialTheme.colorScheme
    @Composable fun T(s: String, color: Color = LocalContentColor.current) =
        Text(s, color = color, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    when {
        t.phase == Phase.Error -> T(statusText(t), c.error)
        t.phase == Phase.Metadata || t.size == 0L -> T(statusText(t))
        t.finished -> {
            T("${size(t.size)} · ")
            T(statusText(t), if (t.phase == Phase.Seeding) c.primary else LocalContentColor.current)
            if (t.up > 0) T(" · ↑ ${speed(t.up.toLong())}")
        }
        t.phase == Phase.Downloading && t.down > 0 -> {
            T("${size(t.done)}/${size(t.size)} · ")
            Ico(R.drawable.ic_download, str(R.string.speed), size = 14.dp)
            T(" ${speed(t.down.toLong())} · ")
            Ico(R.drawable.ic_clock, str(R.string.time_left), size = 14.dp)
            T(" ${eta(t.eta)}")
        }
        else -> T("${size(t.done)}/${size(t.size)} · ${statusText(t)}")
    }
}

// ---------- dialogs ----------

@Composable
private fun DeleteDialog(list: List<Torrent>, close: () -> Unit, done: () -> Unit) {
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        close,
        title = { Text(str(R.string.delete_title)) },
        text = {
            Column {
                Text(str(R.string.delete_text, list.size, list.sumOf { it.fileCount }))
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { files = !files },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(files, { files = it })
                    Text(str(R.string.delete_files), color = MaterialTheme.colorScheme.onSurface)
                }
            }
        },
        confirmButton = {
            TextButton({ Engine.remove(list.map { it.key }, files); close(); done() }) {
                Text(str(R.string.delete), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(close) { Text(str(R.string.cancel), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
    )
}

@Composable
private fun MagnetDialog(a: MainActivity, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { if (text.isEmpty()) text = a.clipboardMagnet() }
    AlertDialog(
        close,
        title = { Text(str(R.string.magnet_link)) },
        text = {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("magnet:?xt=…") }, maxLines = 5)
        },
        confirmButton = { TextButton({ if (a.openText(text)) close() }, enabled = text.isNotBlank()) { Text(str(R.string.add)) } },
        dismissButton = { TextButton(close) { Text(str(R.string.cancel)) } },
    )
}

private fun freeSpace(path: String): Long {
    var f: File? = File(path)
    while (f != null && !f.exists()) f = f.parentFile
    return try { StatFs(f!!.path).availableBytes } catch (e: Exception) { -1 }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddSheet(a: MainActivity, opened: Pending) {
    val resolved by Engine.resolved.collectAsStateWithLifecycle()
    val p = resolved?.takeIf { it.source == opened.source } ?: opened
    var wanted by remember(p) { mutableStateOf(p.files.map { it.index }.toSet()) }
    val total = p.files.filter { it.index in wanted }.sumOf { it.size }
    val free = remember(a.folder) { freeSpace(a.folder) }
    val c = MaterialTheme.colorScheme
    ModalBottomSheet(a::cancelPending, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
            Text(p.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = a::chooseFolder)
                .background(c.surfaceVariant).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Ico(R.drawable.ic_folder, null, c.primary)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(shortPath(a.folder), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    if (free >= 0) Text(str(R.string.free_space, size(free)), fontSize = 12.sp,
                        color = if (total > free) c.error else c.onSurfaceVariant)
                }
                Text(str(R.string.change), color = c.primary, fontSize = 14.sp)
            }
            if (p.files.isEmpty()) Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Text(str(R.string.looking_up),
                    Modifier.padding(start = 14.dp), color = c.onSurfaceVariant, fontSize = 14.sp)
            }
            else {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(str(R.string.selected_of, wanted.size, p.files.size, size(total)), Modifier.weight(1f), fontSize = 14.sp)
                    if (p.files.size > 1) TextButton({
                        wanted = if (wanted.size == p.files.size) emptySet() else p.files.map { it.index }.toSet()
                    }) { Text(if (wanted.size == p.files.size) str(R.string.select_none) else str(R.string.select_all)) }
                }
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(p.files, { it.index }) { f ->
                        fun toggle() { wanted = if (f.index in wanted) wanted - f.index else wanted + f.index }
                        Row(Modifier.fillMaxWidth().clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f.index in wanted, { toggle() })
                            Text(f.path.substringAfterLast('/'), Modifier.weight(1f), fontSize = 14.sp, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            Text(size(f.size), Modifier.padding(start = 8.dp), fontSize = 13.sp, color = c.onSurfaceVariant)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
                OutlinedButton(a::cancelPending, Modifier.weight(1f)) { Text(str(R.string.cancel)) }
                Button({ a.confirm(p, wanted) }, Modifier.weight(1f), enabled = p.files.isEmpty() || wanted.isNotEmpty()) { Text(str(R.string.download)) }
            }
        }
    }
}

private fun shortPath(p: String) = p.replaceFirst("/storage/emulated/0/", str(R.string.phone_storage) + "/")

// ---------- torrent ----------

@Composable
private fun DetailScreen(a: MainActivity, key: String, all: List<Torrent>?) {
    val back = { a.screen = Screen.List }
    BackHandler(onBack = back)
    DisposableEffect(key) { Engine.watchFiles(key); onDispose { Engine.watchFiles(null) } }
    val files by Engine.files.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf(false) }
    val t = all?.find { it.key == key }
    if (t == null) {
        if (all != null) LaunchedEffect(Unit) { back() }
        return
    }
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        TopBar(t.name, nav = { IcoButton(R.drawable.ic_back, str(R.string.back), onClick = back) }) {
            IcoButton(R.drawable.ic_share, str(R.string.share_magnet)) { a.share(listOf(key)) }
            IcoButton(R.drawable.ic_delete, str(R.string.delete)) { deleting = true }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Bar(t.progress, Modifier.weight(1f))
                        Text(percent(t.progress), Modifier.padding(start = 12.dp), fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(12.dp))
                    Info(str(R.string.status), statusText(t), if (t.phase == Phase.Error) c.error else c.onSurface)
                    if (t.size > 0) Info(str(R.string.downloaded), str(R.string.x_of_y, size(t.done), size(t.size)))
                    if (t.phase == Phase.Downloading) Info(str(R.string.time_left), eta(t.eta))
                    Info(str(R.string.speed), "↓ ${speed(t.down.toLong())}   ↑ ${speed(t.up.toLong())}")
                    Info(str(R.string.connected), str(R.string.peers_seeds, t.peers, t.seeds))
                    Info(str(R.string.uploaded), size(t.uploaded))
                    Info(str(R.string.folder), shortPath(t.savePath))
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(12.dp)) {
                        Button({ Engine.setRunning(listOf(key), t.stopped) }, Modifier.weight(1f)) {
                            Text(if (t.stopped) (if (t.finished) str(R.string.seed) else str(R.string.resume)) else str(R.string.pause))
                        }
                        OutlinedButton({ Engine.recheck(key) }, Modifier.weight(1f)) { Text(str(R.string.check_files), maxLines = 1) }
                    }
                }
                if (!t.finished) SwitchRow(str(R.string.sequential), str(R.string.sequential_note),
                    t.sequential) { Engine.setSequential(key, it) }
                if (files.isNotEmpty()) Text(str(R.string.files_n, files.size), Modifier.padding(20.dp, 12.dp, 20.dp, 4.dp),
                    fontWeight = FontWeight.SemiBold)
            }
            items(files, { it.index }) { f ->
                Row(Modifier.fillMaxWidth().clickable { openFile(ctx, "${t.savePath}/${f.path}") }
                    .padding(start = 8.dp, end = 20.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(f.wanted, { Engine.setWanted(key, f.index, it) }, enabled = !f.complete)
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val state = when {
                            f.complete -> str(R.string.tap_to_open)
                            !f.wanted -> str(R.string.skipped)
                            else -> percent(f.done.toFloat() / f.size)
                        }
                        Text("${size(f.size)} · $state", fontSize = 12.sp, color = c.onSurfaceVariant)
                        if (!f.complete && f.wanted) Bar(f.done.toFloat() / f.size, Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
            }
        }
    }
    if (deleting) DeleteDialog(listOf(t), { deleting = false }) { back() }
}

@Composable
private fun Info(name: String, value: String, color: Color = MaterialTheme.colorScheme.onSurface) =
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(name, Modifier.width(112.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), fontSize = 14.sp, color = color)
    }

// ---------- settings ----------

@Composable
private fun SwitchRow(title: String, note: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, set)
    }

@Composable
private fun NumberRow(title: String, note: String, start: Int, min: Int, save: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf(start.toString()) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(text, { s ->
            text = s.filter(Char::isDigit).take(6)
            text.toIntOrNull()?.let { if (it >= min) save(it) }
        }, Modifier.width(104.dp), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = (text.toIntOrNull() ?: -1) < min)
    }
}

@Composable
private fun SettingsScreen(a: MainActivity) {
    val back = { a.screen = Screen.List }
    BackHandler(onBack = back)
    var wifi by remember { mutableStateOf(Engine.wifiOnly) }
    var seed by remember { mutableStateOf(Engine.seed) }
    Column(Modifier.fillMaxSize()) {
        TopBar(str(R.string.settings), nav = { IcoButton(R.drawable.ic_back, str(R.string.back), onClick = back) })
        Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Column(Modifier.fillMaxWidth().clickable(onClick = a::chooseFolder).padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text(str(R.string.download_folder))
                Text(shortPath(a.folder), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (a.folder != Engine.defaultFolder)
                TextButton(a::resetFolder, Modifier.padding(start = 8.dp)) { Text(str(R.string.reset_folder)) }
            SwitchRow(str(R.string.wifi_only), str(R.string.wifi_only_note), wifi) { wifi = it; Engine.wifiOnly = it }
            SwitchRow(str(R.string.seed_after), str(R.string.seed_after_note), seed) {
                seed = it; Engine.seed = it
            }
            NumberRow(str(R.string.down_speed), str(R.string.limit_note), Engine.downLimit, 0) { Engine.downLimit = it }
            NumberRow(str(R.string.up_speed), str(R.string.limit_note), Engine.upLimit, 0) { Engine.upLimit = it }
            NumberRow(str(R.string.max_active), str(R.string.max_active_note), Engine.maxActive, 1) { Engine.maxActive = it }
            if (!a.batteryFree) Column(Modifier.fillMaxWidth().clickable(onClick = a::freeBattery)
                .padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text(str(R.string.background), color = MaterialTheme.colorScheme.primary)
                Text(str(R.string.background_note), fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
