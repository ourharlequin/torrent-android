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

// ---------- общие элементы ----------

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
    Phase.Metadata -> "Получение данных о торренте…"
    Phase.Checking -> "Проверка файлов ${percent(t.progress)}"
    Phase.Queued -> "В очереди"
    Phase.Waiting -> "Ожидание Wi-Fi"
    Phase.Paused -> "Пауза"
    Phase.Seeding -> "Раздача"
    Phase.Done -> "Завершено"
    Phase.Error -> "Ошибка: ${t.error}"
    Phase.Downloading -> if (t.peers == 0) "Поиск пиров" else "Загрузка"
}

// ---------- список ----------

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
            selecting -> TopBar("Выбрано: ${selected.size}",
                nav = { IcoButton(R.drawable.ic_close, "Отменить выбор") { picked = emptySet() } }) {
                TextButton({ picked = shown.map { it.key }.toSet() }) { Text("Выбрать все", fontSize = 16.sp) }
            }
            query != null -> Row(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IcoButton(R.drawable.ic_back, "Закрыть поиск") { query = null }
                TextField(query!!, { query = it }, Modifier.weight(1f), placeholder = { Text("Поиск") }, singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
            }
            else -> TopBar("Торрент") {
                IcoButton(R.drawable.ic_search, "Поиск") { query = "" }
                IcoButton(R.drawable.ic_settings, "Настройки") { a.screen = Screen.Settings }
                Box {
                    IcoButton(R.drawable.ic_add, "Добавить торрент") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Открыть .torrent файл") }, { menu = false; a.chooseFile() },
                            leadingIcon = { Ico(R.drawable.ic_file, null) })
                        DropdownMenuItem({ Text("Вставить magnet-ссылку") }, { menu = false; magnet = true },
                            leadingIcon = { Ico(R.drawable.ic_link, null) })
                    }
                }
            }
        }

        PrimaryTabRow(tab, containerColor = Color.Transparent) {
            listOf("Все", "В процессе", "Завершено").forEachIndexed { i, s ->
                Tab(tab == i, { tab = i }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(s, fontSize = 15.sp, maxLines = 1) })
            }
        }

        if (items.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("${listOf("Все", "В процессе", "Завершено")[tab]} (${shown.size})", Modifier.weight(1f), fontSize = 14.sp)
            val anyRunning = items.any { !it.stopped }
            FilledTonalButton({ if (anyRunning) Engine.pauseAll() else Engine.setRunning(items.map { it.key }, true) }) {
                Ico(if (anyRunning) R.drawable.ic_pause else R.drawable.ic_play, null, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(if (anyRunning) "Приостановить все" else "Продолжить все")
            }
        }

        Box(Modifier.weight(1f)) {
            when {
                all == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                items.isEmpty() -> Empty(a) { magnet = true }
                shown.isEmpty() -> Text(if (query.isNullOrBlank()) "Здесь пока пусто" else "Ничего не найдено",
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
                ActionPill(R.drawable.ic_pause, "Приостановить") { Engine.setRunning(selected, false); picked = emptySet() }
                ActionPill(R.drawable.ic_play, "Продолжить") { Engine.setRunning(selected, true); picked = emptySet() }
                ActionPill(R.drawable.ic_share, "Поделиться magnet-ссылкой") { a.share(selected) }
                ActionPill(R.drawable.ic_delete, "Удалить") { deleting = true }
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
    Text("Нет загрузок", fontSize = 20.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(8.dp))
    Text("Откройте .torrent файл или magnet-ссылку в любом приложении либо добавьте здесь.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    Spacer(Modifier.height(24.dp))
    Button(a::chooseFile) { Text("Открыть .torrent файл") }
    TextButton(onMagnet) { Text("Вставить magnet-ссылку") }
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
                if (t.stopped) "Продолжить" else "Приостановить") { Engine.setRunning(listOf(t.key), t.stopped) }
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
            Ico(R.drawable.ic_download, "Скорость", size = 14.dp)
            T(" ${speed(t.down.toLong())} · ")
            Ico(R.drawable.ic_clock, "Осталось", size = 14.dp)
            T(" ${eta(t.eta)}")
        }
        else -> T("${size(t.done)}/${size(t.size)} · ${statusText(t)}")
    }
}

// ---------- диалоги ----------

@Composable
private fun DeleteDialog(list: List<Torrent>, close: () -> Unit, done: () -> Unit) {
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        close,
        title = { Text("Удалить выбранные торренты?") },
        text = {
            Column {
                Text("Будет удалено торрентов: ${list.size}. Связанных файлов: ${list.sumOf { it.fileCount }}.")
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { files = !files },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(files, { files = it })
                    Text("Также удалить загруженные файлы", color = MaterialTheme.colorScheme.onSurface)
                }
            }
        },
        confirmButton = {
            TextButton({ Engine.remove(list.map { it.key }, files); close(); done() }) {
                Text("Удалить", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(close) { Text("Отмена", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
    )
}

@Composable
private fun MagnetDialog(a: MainActivity, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { if (text.isEmpty()) text = a.clipboardMagnet() }
    AlertDialog(
        close,
        title = { Text("Magnet-ссылка") },
        text = {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("magnet:?xt=…") }, maxLines = 5)
        },
        confirmButton = { TextButton({ if (a.openText(text)) close() }, enabled = text.isNotBlank()) { Text("Добавить") } },
        dismissButton = { TextButton(close) { Text("Отмена") } },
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
                    if (free >= 0) Text("Свободно ${size(free)}", fontSize = 12.sp,
                        color = if (total > free) c.error else c.onSurfaceVariant)
                }
                Text("Изменить", color = c.primary, fontSize = 14.sp)
            }
            if (p.files.isEmpty()) Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Text("Ищем список файлов у раздающих. Можно не ждать: тогда скачается всё, а лишнее отключите позже.",
                    Modifier.padding(start = 14.dp), color = c.onSurfaceVariant, fontSize = 14.sp)
            }
            else {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Выбрано ${wanted.size} из ${p.files.size} · ${size(total)}", Modifier.weight(1f), fontSize = 14.sp)
                    if (p.files.size > 1) TextButton({
                        wanted = if (wanted.size == p.files.size) emptySet() else p.files.map { it.index }.toSet()
                    }) { Text(if (wanted.size == p.files.size) "Снять все" else "Выбрать все") }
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
                OutlinedButton(a::cancelPending, Modifier.weight(1f)) { Text("Отмена") }
                Button({ a.confirm(p, wanted) }, Modifier.weight(1f), enabled = p.files.isEmpty() || wanted.isNotEmpty()) { Text("Скачать") }
            }
        }
    }
}

private fun shortPath(p: String) = p.replaceFirst("/storage/emulated/0/", "Память телефона/")

// ---------- торрент ----------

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
        TopBar(t.name, nav = { IcoButton(R.drawable.ic_back, "Назад", onClick = back) }) {
            IcoButton(R.drawable.ic_share, "Поделиться magnet-ссылкой") { a.share(listOf(key)) }
            IcoButton(R.drawable.ic_delete, "Удалить") { deleting = true }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Bar(t.progress, Modifier.weight(1f))
                        Text(percent(t.progress), Modifier.padding(start = 12.dp), fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(12.dp))
                    Info("Состояние", statusText(t), if (t.phase == Phase.Error) c.error else c.onSurface)
                    if (t.size > 0) Info("Скачано", "${size(t.done)} из ${size(t.size)}")
                    if (t.phase == Phase.Downloading) Info("Осталось", eta(t.eta))
                    Info("Скорость", "↓ ${speed(t.down.toLong())}   ↑ ${speed(t.up.toLong())}")
                    Info("Подключено", "пиров ${t.peers}, из них сидов ${t.seeds}")
                    Info("Отдано", size(t.uploaded))
                    Info("Папка", shortPath(t.savePath))
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(12.dp)) {
                        Button({ Engine.setRunning(listOf(key), t.stopped) }, Modifier.weight(1f)) {
                            Text(if (t.stopped) (if (t.finished) "Раздавать" else "Продолжить") else "Приостановить")
                        }
                        OutlinedButton({ Engine.recheck(key) }, Modifier.weight(1f)) { Text("Проверить файлы", maxLines = 1) }
                    }
                }
                if (!t.finished) SwitchRow("Качать по порядку", "Чтобы смотреть видео, не дожидаясь конца загрузки",
                    t.sequential) { Engine.setSequential(key, it) }
                if (files.isNotEmpty()) Text("Файлы (${files.size})", Modifier.padding(20.dp, 12.dp, 20.dp, 4.dp),
                    fontWeight = FontWeight.SemiBold)
            }
            items(files, { it.index }) { f ->
                Row(Modifier.fillMaxWidth().clickable { openFile(ctx, "${t.savePath}/${f.path}") }
                    .padding(start = 8.dp, end = 20.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(f.wanted, { Engine.setWanted(key, f.index, it) }, enabled = !f.complete)
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val state = when {
                            f.complete -> "нажмите, чтобы открыть"
                            !f.wanted -> "не скачивать"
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

// ---------- настройки ----------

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
        TopBar("Настройки", nav = { IcoButton(R.drawable.ic_back, "Назад", onClick = back) })
        Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Column(Modifier.fillMaxWidth().clickable(onClick = a::chooseFolder).padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text("Папка для загрузок")
                Text(shortPath(a.folder), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (a.folder != Engine.defaultFolder)
                TextButton(a::resetFolder, Modifier.padding(start = 8.dp)) { Text("Вернуть папку по умолчанию") }
            SwitchRow("Только по Wi-Fi", "Не тратить мобильный интернет", wifi) { wifi = it; Engine.wifiOnly = it }
            SwitchRow("Раздавать после загрузки", "Если выключить, готовые торренты останавливаются сами", seed) {
                seed = it; Engine.seed = it
            }
            NumberRow("Скорость загрузки", "КБ/с, 0 — без ограничений", Engine.downLimit, 0) { Engine.downLimit = it }
            NumberRow("Скорость раздачи", "КБ/с, 0 — без ограничений", Engine.upLimit, 0) { Engine.upLimit = it }
            NumberRow("Загрузок одновременно", "Остальные ждут в очереди", Engine.maxActive, 1) { Engine.maxActive = it }
            if (!a.batteryFree) Column(Modifier.fillMaxWidth().clickable(onClick = a::freeBattery)
                .padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text("Разрешить работу в фоне", color = MaterialTheme.colorScheme.primary)
                Text("Чтобы система не останавливала долгие загрузки при выключенном экране", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
