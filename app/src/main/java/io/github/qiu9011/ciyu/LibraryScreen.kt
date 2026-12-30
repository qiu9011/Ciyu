package io.github.qiu9011.ciyu

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

private enum class LibrarySort(val label: String) {
    Name("名称"), Added("添加时间"), Modified("修改时间")
}

private enum class LibraryFilter(val label: String) {
    All("全部"), Lyrics("缺歌词"), Cover("缺封面"), Duplicates("重复项")
}

private sealed interface LibraryEntry {
    val key: String

    data class Song(val track: Track) : LibraryEntry {
        override val key = track.uri.toString()
        val display = track.display
        val searchText = listOf(display, track.artist, track.album, track.name, track.folder)
            .joinToString(" ").lowercase(Locale.ROOT)
    }

    data class Folder(val path: String, val count: Int) : LibraryEntry {
        override val key = "folder:$path"
    }
}

@Composable
fun LibraryScreen(
    tracks: List<Track>,
    state: LazyListState,
    loading: Boolean,
    hasPermission: Boolean,
    selected: Set<Uri>,
    onPermission: () -> Unit,
    onFile: () -> Unit,
    onTree: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (Track) -> Unit,
    onSelection: (Set<Uri>) -> Unit,
    activeTrack: Uri?,
    paneWidth: androidx.compose.ui.unit.Dp,
    short: Boolean,
    dock: Boolean,
    onBatch: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val focus=LocalFocusManager.current
    val largeText=LocalDensity.current.fontScale >= 1.45f
    val indexRevision = LibraryIndex.revision
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.All) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.Name) }
    var descending by rememberSaveable { mutableStateOf(false) }
    var grouped by rememberSaveable { mutableStateOf(false) }
    var collapsedFolders by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })
    ) { mutableStateOf(emptySet()) }
    var importsOpen by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    val currentSelection = rememberUpdatedState(selected)
    val onSelect = rememberUpdatedState(onSelection)
    val onTrackOpen = rememberUpdatedState(onOpen)
    val toggle: (Track) -> Unit = remember {
        { track ->
            val value = currentSelection.value
            onSelect.value(if (track.uri in value) value - track.uri else value + track.uri)
        }
    }

    val searchable = produceState(emptyList<LibraryEntry.Song>(), tracks) {
        value = withContext(Dispatchers.Default) {
            tracks.map {
                ensureActive()
                LibraryEntry.Song(it)
            }
        }
    }.value
    val ordered = produceState(emptyList<LibraryEntry.Song>(), searchable, sort, descending) {
        value = withContext(Dispatchers.Default) {
            val collator = Collator.getInstance(Locale.getDefault())
            val byName = Comparator<LibraryEntry.Song> { first, second ->
                collator.compare(first.display, second.display)
            }
            val order = when (sort) {
                LibrarySort.Name -> byName
                LibrarySort.Added -> compareBy<LibraryEntry.Song> { it.track.added }.then(byName)
                LibrarySort.Modified -> compareBy<LibraryEntry.Song> { it.track.modified }.then(byName)
            }
            val sortedOrder = (if (descending) order.reversed() else order).thenBy { it.key }
            searchable.sortedWith { first, second ->
                ensureActive()
                sortedOrder.compare(first, second)
            }
        }
    }.value
    val term = query.trim().lowercase(Locale.ROOT)
    val matchesQuery = produceState(emptyList<LibraryEntry.Song>(), ordered, term) {
        if (term.isEmpty()) {
            value = ordered
        } else {
            delay(120)
            value = withContext(Dispatchers.Default) {
                ordered.filter { song ->
                    ensureActive()
                    term in song.searchText
                }
            }
        }
    }.value

    val possibleDuplicates = produceState(emptyMap<String, LibraryIndex.Duplicate>(), tracks) {
        value = LibraryIndex.possibleDuplicates(tracks)
    }.value
    var identicalFiles by remember(tracks, indexRevision) {
        mutableStateOf<Map<String, LibraryIndex.Duplicate>?>(null)
    }
    val showDuplicates = filter == LibraryFilter.Duplicates
    LaunchedEffect(context, tracks, indexRevision, showDuplicates) {
        if (showDuplicates && identicalFiles == null) {
            identicalFiles = LibraryIndex.identicalFiles(context, tracks)
        }
    }

    val needsTags = filter == LibraryFilter.Lyrics || filter == LibraryFilter.Cover
    var tagResults by remember(matchesQuery, needsTags, indexRevision) {
        mutableStateOf<Map<String, LibraryIndex.Tags>?>(null)
    }
    LaunchedEffect(context, matchesQuery, needsTags, indexRevision) {
        if (!needsTags) return@LaunchedEffect
        tagResults = LibraryIndex.tags(context, matchesQuery.asSequence().map { it.track })
    }

    val duplicateCandidates = possibleDuplicates.takeIf { showDuplicates }
    val verifiedDuplicates = identicalFiles.takeIf { showDuplicates }
    val entries = produceState(
        emptyList<LibraryEntry>(), matchesQuery, filter, grouped, tagResults,
        duplicateCandidates to verifiedDuplicates
    ) {
        value = withContext(Dispatchers.Default) {
            val songs = if (filter == LibraryFilter.All) matchesQuery else matchesQuery.filter { song ->
                ensureActive()
                when (filter) {
                    LibraryFilter.All -> true
                    LibraryFilter.Lyrics -> tagResults?.get(song.key)?.lyrics == false
                    LibraryFilter.Cover -> tagResults?.get(song.key)?.cover == false
                    LibraryFilter.Duplicates -> duplicateCandidates?.containsKey(song.key) == true ||
                        verifiedDuplicates?.containsKey(song.key) == true
                }
            }
            if (grouped) buildList {
                val collator = Collator.getInstance(Locale.getDefault())
                val folders = songs.groupBy { it.track.folder.trimEnd('/') }
                for (folder in folders.keys.sortedWith(collator)) {
                    val members = folders.getValue(folder)
                    add(LibraryEntry.Folder(folder, members.size))
                    addAll(members)
                }
            } else songs
        }
    }.value
    val visibleEntries = remember(entries, grouped, collapsedFolders) {
        if (!grouped || collapsedFolders.isEmpty()) entries else entries.filter { entry ->
            entry is LibraryEntry.Folder ||
                (entry is LibraryEntry.Song && entry.track.folder.trimEnd('/') !in collapsedFolders)
        }
    }
    val filtering = (tracks.isNotEmpty() && term.isBlank() && filter==LibraryFilter.All && entries.isEmpty()) || (needsTags && tagResults == null) ||
        (showDuplicates && identicalFiles == null)

    val narrow = paneWidth < 350.dp || largeText
    val actions: @Composable () -> Unit = {
        Box {
            IconButton({ importsOpen = true }) {
                Icon(Icons.Rounded.MoreVert, "曲库操作")
            }
            DropdownMenu(importsOpen, { importsOpen = false }) {
                DropdownMenuItem({ Text("选择文件") }, {
                    importsOpen = false
                    onFile()
                }, leadingIcon = { Icon(Icons.Rounded.AudioFile, null) })
                DropdownMenuItem({ Text("选择目录") }, {
                    importsOpen = false
                    onTree()
                }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) })
                DropdownMenuItem({ Text("刷新曲库") }, {
                    importsOpen = false
                    LibraryIndex.invalidateAll()
                    onRefresh()
                }, enabled = hasPermission, leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
                if (!hasPermission) {
                    DropdownMenuItem({ Text("授权扫描") }, {
                        importsOpen = false
                        onPermission()
                    })
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (selected.isNotEmpty()) {
            Surface(color = colors.primaryContainer, shape = RoundedCornerShape(25.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ onSelection(emptySet()) }) { Icon(Icons.Rounded.Close, "取消选择") }
                    Text("已选 ${selected.size} 首", Modifier.weight(1f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    FrostButton(onBatch, modifier = Modifier.padding(end = 6.dp)) { Text("批量编辑") }
                }
            }
        } else {
            if (!short || tracks.isEmpty()) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!narrow) AudioMark(Modifier.padding(end=10.dp))
                Text("我的曲库", Modifier.weight(1f).semantics { heading() },
                    style = if (narrow) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold)
                if (tracks.isNotEmpty() && !largeText) {
                    Text("${tracks.size} 首", Modifier.background(colors.surface.copy(alpha=.8f),CircleShape)
                        .padding(horizontal=12.dp, vertical=5.dp),color = colors.primary,
                        style = MaterialTheme.typography.labelLarge)
                }
                actions()
            }
            if (tracks.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    OutlinedTextField(
                        query,
                        { query = it; state.requestScrollToItem(0) },
                        modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = if(short) 2.dp else 8.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                        shape = RoundedCornerShape(20.dp),
                        placeholder = { Text("搜索歌名、歌手或文件名", maxLines = 1) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = if (query.isEmpty()) null else {
                            { IconButton({ query = ""; state.requestScrollToItem(0) }) { Icon(Icons.Rounded.Close, "清空搜索") } }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = colors.surface.copy(alpha=.55f),
                            focusedContainerColor = colors.surface,
                            unfocusedBorderColor = colors.outlineVariant
                        )
                    )
                    if (short) actions()
                }
                if (!short || !keyboardVisible()) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LibraryFilter.entries.forEach { option ->
                            FilterChip(filter == option, {
                                filter = option
                                state.requestScrollToItem(0)
                            }, { Text(option.label) }, shape = CircleShape,
                                colors=FilterChipDefaults.filterChipColors(
                                    selectedContainerColor=colors.primary.copy(.12f),selectedLabelColor=colors.primary,
                                    containerColor=colors.surface.copy(alpha=.5f)),
                                border=null)
                        }
                    }
                    Box {
                        IconButton({ sortOpen = true }) {
                            Icon(Icons.Rounded.Sort, "排序与分组，当前${sort.label}${if (descending) "降序" else "升序"}")
                        }
                        DropdownMenu(sortOpen, { sortOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("按文件夹分组") },
                                onClick = {
                                    grouped = !grouped
                                    sortOpen = false
                                    state.requestScrollToItem(0)
                                },
                                leadingIcon = { Icon(Icons.Rounded.Folder, null) },
                                trailingIcon = { if (grouped) Icon(Icons.Rounded.Check, null) }
                            )
                            HorizontalDivider()
                            for (key in LibrarySort.entries) {
                                for (reverse in listOf(false, true)) {
                                    DropdownMenuItem(
                                        text = { Text("${key.label} · ${if (reverse) "降序" else "升序"}") },
                                        onClick = {
                                            sort = key
                                            descending = reverse
                                            sortOpen = false
                                            state.requestScrollToItem(0)
                                        },
                                        trailingIcon = {
                                            if (sort == key && descending == reverse) Icon(Icons.Rounded.Check, null)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (loading || filtering) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
        }
        val showSetup = tracks.isEmpty() && !loading
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, if (dock) 100.dp else 16.dp)
        ) {
            if (showSetup) item(key = "setup", contentType = "setup") {
                LibrarySetup(hasPermission, onPermission, onFile, onTree)
            }
            if (!showSetup && !loading && !filtering && entries.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    val message = when {
                        tracks.isEmpty() -> "曲库为空"
                        filter == LibraryFilter.Duplicates && query.isBlank() -> "未发现重复项"
                        else -> "没有符合条件的歌曲"
                    }
                    Text(message, Modifier.padding(6.dp, 36.dp), color = colors.onSurfaceVariant)
                }
            }
            if (filter == LibraryFilter.Duplicates && entries.isNotEmpty()) {
                item(key = "duplicate-explanation", contentType = "description") {
                    Text(
                        "可疑同曲按歌名、歌手和时长识别。相同文件已核对文件内容。",
                        Modifier.padding(horizontal = 5.dp, vertical = 8.dp),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            if (needsTags && tagResults?.let { it.size < matchesQuery.size } == true) {
                item(key = "unreadable-tags", contentType = "description") {
                    Text("部分歌曲的标签无法读取",
                        Modifier.padding(horizontal = 5.dp, vertical = 8.dp),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            items(visibleEntries, key = { it.key }, contentType = { it is LibraryEntry.Song }) { entry ->
                when (entry) {
                    is LibraryEntry.Folder -> LibraryFolderHeading(
                        folder = entry,
                        expanded = entry.path !in collapsedFolders,
                        onToggle = {
                            collapsedFolders = if (entry.path in collapsedFolders) {
                                collapsedFolders - entry.path
                            } else {
                                collapsedFolders + entry.path
                            }
                        }
                    )
                    is LibraryEntry.Song -> LibraryTrackRow(
                        context = context,
                        track = entry.track,
                        indexRevision = indexRevision,
                        duplicate = identicalFiles?.get(entry.key) ?: possibleDuplicates[entry.key],
                        filter = filter,
                        open = entry.track.uri == activeTrack,
                        isSelected = { entry.track.uri in currentSelection.value },
                        onClick = {
                            if (currentSelection.value.isEmpty()) onTrackOpen.value(entry.track)
                            else toggle(entry.track)
                        },
                        onLongClick = if (activeTrack == null) ({ toggle(entry.track) }) else null
                    )
                }
            }
        }
    }
}

@Composable
private fun LibrarySetup(
    hasPermission: Boolean,
    onPermission: () -> Unit,
    onFile: () -> Unit,
    onTree: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(28.dp)
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = RoundedCornerShape(18.dp), color = colors.primaryContainer) {
                Icon(Icons.Rounded.LibraryMusic, null, Modifier.padding(13.dp).size(28.dp),
                    tint = colors.onPrimaryContainer)
            }
            Text(if (hasPermission) "曲库还没有歌曲" else "浏览本机音乐",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                if (hasPermission) "可以打开指定歌曲，也可以一次导入整个文件夹。"
                else "授权后可扫描本机曲库。也可以直接选择音乐文件或目录。",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
            )
            if (hasPermission) {
                FrostButton(onFile) { Text("选择文件") }
                TextButton(onTree) { Text("选择目录") }
            } else {
                FrostButton(onPermission) { Text("授权扫描曲库") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onFile) { Text("选择文件") }
                    TextButton(onTree) { Text("选择目录") }
                }
            }
        }
    }
}

@Composable
private fun LibraryFolderHeading(folder: LibraryEntry.Folder, expanded: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp)
        .clip(RoundedCornerShape(12.dp))
        .clickable(onClickLabel = if (expanded) "收起文件夹" else "展开文件夹", onClick = onToggle)
        .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
        .heightIn(min = 48.dp).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (expanded) Icons.Rounded.FolderOpen else Icons.Rounded.Folder,
            null, Modifier.size(17.dp), tint = colors.primary)
        Text(folder.path.ifBlank { "未分类" }, Modifier.weight(1f), maxLines = 1,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        Text("${folder.count} 首", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Icon(if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
            null, Modifier.size(22.dp), tint = colors.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryTrackRow(
    context: Context,
    track: Track,
    indexRevision: Int,
    duplicate: LibraryIndex.Duplicate?,
    filter: LibraryFilter,
    open: Boolean,
    isSelected: () -> Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?
) {
    val checked by remember(track.uri, isSelected) {
        derivedStateOf(structuralEqualityPolicy()) { isSelected() }
    }
    val version = remember(track, indexRevision) { LibraryIndex.version(track) }
    val artwork by key(version) {
        val cached = remember(version) { LibraryIndex.cachedArtwork(version) }
        produceState(cached, context, version) {
            value = LibraryIndex.artwork(context, track.uri, version)
        }
    }
    val shape = RoundedCornerShape(19.dp)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape).then(if (checked || open) Modifier.background(colors.primaryContainer) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "选择歌曲")
            .semantics { selected = checked || open }
            .padding(horizontal = 5.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        LibraryThumbnail(artwork.image, checked, track.display.hashCode())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(track.display.ifBlank { "未知歌曲" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val subtitle = remember(track) {
                listOf(track.artist.ifBlank { "未知艺术家" }, track.ext.uppercase(Locale.ROOT))
                    .filter(String::isNotBlank).joinToString(" · ")
            }
            Text(
                subtitle,
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }
        val tagStatus = when {
            filter == LibraryFilter.Cover -> "缺封面"
            filter == LibraryFilter.Lyrics || artwork.tags?.lyrics == false -> "缺歌词"
            else -> null
        }
        val duration = remember(track.duration) { track.duration.takeIf { it > 0 }?.let(::formatTime) }
        val status = duplicate?.label ?: tagStatus ?: duration
        status?.let {
            Text(it, Modifier.widthIn(max = 78.dp), maxLines=1, overflow=TextOverflow.Ellipsis, color = colors.secondary,
                style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun LibraryThumbnail(image: ImageBitmap?, selected: Boolean, seed:Int) {
    val scheme = colors
    val palette=remember(seed) {
        val index=(seed xor (seed ushr 12)) and 7
        when(index) {
            0,1 -> listOf(0xffb3dace,0xffd2ebff,0xff12675c,0xff338da3)
            2 -> listOf(0xffffcea4,0xffffe5c5,0xff923f49,0xffd87547)
            3,4 -> listOf(0xffa8d7f5,0xffe8f6f4,0xff234875,0xff559ac4)
            5 -> listOf(0xffdee6a5,0xffffeac5,0xff3f573b,0xff99a955)
            else -> listOf(0xffc5c1fb,0xfffae5ed,0xff4a487f,0xff8271b9)
        }.map {androidx.compose.ui.graphics.Color(it)}
    }
    val placeholder = remember(palette) {Brush.linearGradient(palette.take(2))}
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(15.dp)).background(placeholder),
        contentAlignment = Alignment.Center
    ) {
        if (image != null) {
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val w=size.width
                val h=size.height
                val x=(.27f+((seed ushr 1) and 7)*.06f)*w
                drawCircle(androidx.compose.ui.graphics.Color(0xfffff6d1),w*.14f,
                    androidx.compose.ui.geometry.Offset(x,h*.32f))
                drawCircle(palette[3].copy(alpha=.62f),w*.78f,
                    androidx.compose.ui.geometry.Offset(w*.88f,h*1.24f))
                drawCircle(palette[2].copy(alpha=.7f),w*.86f,
                    androidx.compose.ui.geometry.Offset(w*.09f,h*1.42f))
                drawCircle(palette[2].copy(alpha=.92f),w*.84f,
                    androidx.compose.ui.geometry.Offset(w*.78f,h*1.57f))
            }
            Icon(Icons.Rounded.MusicNote, null, Modifier.align(Alignment.TopEnd).padding(6.dp).size(14.dp), tint = palette[2])
        }
        if (selected) {
            Surface(shape = CircleShape, color = scheme.primary, contentColor = scheme.onPrimary) {
                Icon(Icons.Rounded.Check, null, Modifier.padding(5.dp).size(17.dp))
            }
        }
    }
}
