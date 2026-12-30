package io.github.qiu9011.ciyu.search

import io.github.qiu9011.ciyu.GlassPanel
import io.github.qiu9011.ciyu.PageChange
import io.github.qiu9011.ciyu.LocalModalArea
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import io.github.qiu9011.ciyu.GlassSwitch
import io.github.qiu9011.ciyu.FrostButton
import io.github.qiu9011.ciyu.frost
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

private val labels = mapOf(
    "TITLE" to "标题", "ARTIST" to "艺术家", "ALBUM" to "专辑", "ALBUMARTIST" to "专辑艺术家",
    "DATE" to "日期", "LANGUAGE" to "语言", "GENRE" to "流派", "DISCNUMBER" to "碟号",
    "TRACKNUMBER" to "曲序", "LYRICIST" to "作词", "COMPOSER" to "作曲", "COMMENT" to "备注",
    "QQMUSIC_ID" to "QQ 音乐曲目 ID", "NETEASE_ID" to "网易云曲目 ID"
)

@Composable
fun SourceSettings(networkOnly:Boolean=false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val routes = remember { mutableStateMapOf<Pair<Provider,Boolean>,String>() }
    var test by remember { mutableStateOf<Job?>(null) }
    var dns by remember { mutableStateOf(CatalogDns.enabled) }
    var wifiOnly by remember { mutableStateOf(CatalogDns.wifiOnly) }
    if(networkOnly) {
        GlassPanel {
        Row(Modifier.fillMaxWidth().padding(bottom=10.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end=12.dp)) {
                Text("仅用 Wi-Fi 直连搜索")
                Text("开启后，搜索、歌词和封面请求直接使用 Wi-Fi，不经过 VPN 或系统代理。断开 Wi-Fi 时停止联网。",style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GlassSwitch(wifiOnly, { on ->
                wifiOnly=on
                CatalogDns.wifiOnly=on
                routes.clear()
                context.getSharedPreferences("providers",0).edit().putBoolean("wifiOnly",on).apply()
            },enabled=test==null)
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end=12.dp)) {
                Text("备用域名解析")
                Text("仅当系统 DNS 失败时向阿里或 Cloudflare 查询域名，使用 VPN 或私人 DNS 时停用。",style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GlassSwitch(dns, { on ->
                dns=on
                routes.clear()
                CatalogDns.enabled=on
                context.getSharedPreferences("providers",0).edit().putBoolean("dnsFallback",on).apply()
            },enabled=test==null)
        }
        }
        return
    }
    FrostButton(modifier = Modifier.fillMaxWidth(), onClick={
        if(test!=null) test?.cancel()
        else {
            routes.clear()
            test=scope.launch {
                try {
                    val gate=Semaphore(3)
                    coroutineScope {
                        for(source in Provider.entries) launch {
                            gate.withPermit {
                                for(backup in listOf(false,true)) {
                                    val key=source to backup
                                    routes[key]="检测中"
                                    val start=android.os.SystemClock.elapsedRealtime()
                                    routes[key]=try {
                                        val songs=withTimeoutOrNull(source.routeTimeout){searchRoute(source,source.testQuery,backup)}
                                        when {
                                            songs==null -> "超时"
                                            songs.isEmpty() -> "无结果"
                                            songs.none { it.matchesSample(source.testQuery) } -> "未命中样本"
                                            else -> "${songs.size} 条 · ${android.os.SystemClock.elapsedRealtime()-start} ms"
                                        }
                                    } catch(e: Exception) {
                                        report(source,"线路检测",e)
                                        issue(e)
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    routes.keys.toList().filter { routes[it]=="检测中" }.forEach { routes.remove(it) }
                    test=null
                }
            }
        }
    }) { Text(if(test==null)"检测所有主备" else "停止检测") }
    GlassPanel {
        Text("开启后参与搜索和批量补全。Spotify 匿名搜索会使用外部曲目索引。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Provider.entries.forEach { source ->
            var checked by remember(source) { mutableStateOf(source.enabled(context)) }
            Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = {
                checked = it
                source.set(context,it)
            }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(source.label, fontWeight = FontWeight.Medium)
                    Text(source.capabilities, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    routes[source to false]?.let { main ->
                        Text("主线  $main    备用  ${routes[source to true] ?: "待测"}",
                            style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.primary)
                    }
                }
                GlassSwitch(checked, onCheckedChange = null)
            }
        }
    }
    GlassPanel {
        Text("Spotify 支持曲目链接和「歌手 - 歌名」。未授权时会向 AMLL 或 ListenBrainz 查询曲目编号，部分歌曲可能缺少专辑信息。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        SpotifyLoginSettings()
        val handler=LocalUriHandler.current
        TextButton(onClick={ runCatching { handler.openUri("https://lrc.red/") } }) { Text("歌词来源 · lrc.red ↗") }
    }
}

private enum class Kind(val title: String) {
    ALL("综合"), TAGS("标签"), LYRICS("歌词"), COVER("封面");
    fun allows(song: Song) = when (this) {
        TAGS -> song.tags.isNotEmpty()
        LYRICS -> song.canProvideLyrics
        COVER -> song.canProvideCover
        else -> true
    }
}

private data class SourceResult(val songs: List<Song> = emptyList(), val error: String? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchSheet(query: String, onDismiss: () -> Unit, onApply: (Map<String,String>, ByteArray?) -> Unit) {
    val context = LocalContext.current
    val spotifyLink=remember(query){spotifyId(query)!=null}
    val sources by produceState<List<SearchSource>?>(null, query) {
        value = withContext(Dispatchers.IO) { enabledSources(context, spotifyLink) }
    }
    val available = sources ?: emptyList()
    val states = remember(query) { mutableStateMapOf<SearchSource, SourceResult>() }
    var kind by rememberSaveable(query) { mutableStateOf(Kind.ALL) }
    var filter by remember(query) { mutableStateOf<SearchSource?>(null) }
    val sourceFilter = filter?.takeIf { it in available }
    val active = available.filter { sourceFilter == null || sourceFilter == it }
    var selected by remember(query) { mutableStateOf<Song?>(null) }
    var retry by remember(query) { mutableIntStateOf(0) }
    LaunchedEffect(query, active, retry) {
        val throttle = Semaphore(5)
        for (source in active) {
            if (source in states) continue
            launch {
                throttle.withPermit {
                    states[source] = try {
                        val found = withTimeoutOrNull(source.routeTimeout * 2 + 500) { catalog(source, query) }
                            ?: throw RemoteIssue("请求超时")
                        SourceResult(found)
                    } catch (e: Exception) {
                        report(source,"曲目检索",e)
                        SourceResult(error=issue(e))
                    }
                }
            }
        }
    }
    val resultsState = remember(kind,sourceFilter) { LazyListState() }
    val area = LocalModalArea.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    ModalBottomSheet(
        modifier = Modifier.absoluteOffset(x=area?.dx ?: 0.dp).heightIn(max=area?.height ?: androidx.compose.ui.unit.Dp.Infinity),
        sheetMaxWidth = minOf(680.dp, area?.width ?: 680.dp),
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        BackHandler(selected != null) { selected=null }
        PageChange(selected,Modifier.fillMaxWidth().fillMaxHeight(.90f),order={ if(it==null) 0 else 1 }) { song ->
            Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
                if (song == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("搜索结果", style=MaterialTheme.typography.titleLarge, fontWeight=FontWeight.Bold)
                            Text(query, maxLines=1, overflow=TextOverflow.Ellipsis, color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SourceFilter(available,sourceFilter) { filter=it }
                    }
                    val offset=animateFloatAsState(kind.ordinal.toFloat(), spring(.93f,540f),label="结果类型")
                    Box(Modifier.fillMaxWidth().padding(vertical=12.dp).clip(RoundedCornerShape(28.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer).padding(4.dp)) {
                        Box(Modifier.matchParentSize()) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(1f / Kind.entries.size)
                                .graphicsLayer { translationX=size.width*offset.value*(if(rtl) -1 else 1) }
                                .frost(accent=true))
                        }
                        Row {
                            Kind.entries.forEach { tab ->
                                val chosen = kind == tab
                                Box(Modifier.weight(1f).clip(RoundedCornerShape(24.dp))
                                    .selectable(chosen,role=Role.Tab,onClick={ kind=tab }).heightIn(min=44.dp),contentAlignment=Alignment.Center) {
                                    Text(tab.title,fontWeight=if(chosen) FontWeight.Bold else FontWeight.Normal,
                                        color=if(chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }
                    val pending = active.count { it !in states }
                    val outcomes = active.mapNotNull { states[it] }
                    val matches = outcomes.flatMap { it.songs }.filter(kind::allows)
                    val rows = remember(matches,query) {
                        // Show each platform's first candidate before its less relevant results.
                        val ranked = matches.groupBy { it.source }.values
                        val interleaved=(0 until (ranked.maxOfOrNull { it.size } ?: 0)).flatMap { i -> ranked.mapNotNull { it.getOrNull(i) } }
                        rankForDisplay(interleaved,query)
                    }
                    if (pending > 0) LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
                    val issues = active.mapNotNull { source -> states[source]?.error?.let { source.label+" · "+it } }
                    if (issues.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Text(issues.joinToString("，"),Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,
                                color=MaterialTheme.colorScheme.error, maxLines=2, overflow=TextOverflow.Ellipsis)
                            TextButton(enabled=pending==0, onClick={
                                active.filter { states[it]?.error != null }.forEach { states.remove(it) }
                                retry++
                            }) { Text("重试") }
                        }
                    }
                    if (rows.isEmpty()) {
                        val note = when {
                            sources == null -> "正在读取搜索源…"
                            spotifyLink && available.isEmpty() -> "请先在设置中开启 Spotify 搜索源"
                            available.isEmpty() -> "请先在设置中启用搜索源"
                            pending > 0 -> "正在搜索 "+pending+" 个来源…"
                            kind == Kind.LYRICS && active.none { it.lyrics } -> "此来源不提供歌词，请切换搜索源"
                            kind == Kind.COVER && active.none { it.cover } -> "此来源不提供封面，请切换搜索源"
                            issues.size == active.size -> "所选来源暂不可用"
                            active.singleOrNull()==Provider.SPOTIFY -> "试试输入「歌手 - 歌名」或粘贴 Spotify 曲目链接"
                            else -> "没有匹配的结果，试试只输入歌名"
                        }
                        Text(note,Modifier.padding(vertical=24.dp))
                    }
                    key(kind,sourceFilter) {
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=resultsState,contentPadding=PaddingValues(bottom=24.dp)) {
                            items(rows,key={ it.source.name+":"+it.id },contentType={ "song" }) { entry ->
                                MatchRow(entry,kind) { selected=entry }
                            }
                        }
                    }
                } else {
                    val alternate = if(sourceFilter==null) song.alternativeArt(states.values.flatMap { it.songs }) else null
                    Selection(song,kind,alternate,{selected=null}) { tags,picture ->
                        onApply(tags,picture)
                        scope.launch {
                            sheet.hide()
                            if (!sheet.isVisible) onDismiss()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceFilter(enabled: List<SearchSource>,current: SearchSource?, select: (SearchSource?)->Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick={menu=true}) {
            Text(current?.label ?: "全部来源", Modifier.widthIn(max=140.dp), maxLines=1, overflow=TextOverflow.Ellipsis)
            Icon(Icons.Rounded.KeyboardArrowDown,contentDescription="筛选搜索源")
        }
        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
            (listOf(null)+enabled).forEach { provider ->
                DropdownMenuItem(text={
                    Text((provider?.label ?: "全部来源")+if (current==provider) " ✓" else "")
                },onClick={menu=false;select(provider)})
            }
        }
    }
}

@Composable
private fun MatchRow(song: Song,kind: Kind, select: ()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=select).padding(vertical=10.dp),
        horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
        val size = if (kind==Kind.COVER) 90.dp else 58.dp
        Box(Modifier.size(size).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment=Alignment.Center) {
            Icon(Icons.Rounded.MusicNote,null,tint=MaterialTheme.colorScheme.onSecondaryContainer)
            if (kind!=Kind.LYRICS && song.canProvideCover && (song.source !is PluginSource || song.cover.isNotBlank())) {
                CoverPreview(song, null, Modifier.fillMaxSize())
            }
        }
        Column(Modifier.weight(1f)) {
            Text(song.source.label+if (song.backup) " · 备用" else "", color=MaterialTheme.colorScheme.primary,
                modifier=Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha=.09f),RoundedCornerShape(8.dp))
                    .padding(horizontal=7.dp,vertical=2.dp), style=MaterialTheme.typography.labelMedium)
            Text(song.title, fontWeight=FontWeight.SemiBold, maxLines=2, overflow=TextOverflow.Ellipsis)
            Text(listOf(song.artist,song.album).filter(String::isNotBlank).joinToString(" · "),
                color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis,
                style=MaterialTheme.typography.bodySmall)
        }
        if (song.ms>0) Text(String.format(Locale.ROOT,"%d:%02d",song.ms/60000,song.ms/1000%60),
            style=MaterialTheme.typography.labelMedium)
        Icon(Icons.Rounded.ChevronRight,null,Modifier.size(19.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.4f))
}

@Composable
private fun Choice(label:String, detail:String, checked:Boolean, change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value=checked,role=Role.Checkbox,onValueChange=change)
        .padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        Checkbox(checked,onCheckedChange=null)
        Column(Modifier.padding(start=12.dp)) {
            Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
            Text(detail,maxLines=4,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ColumnScope.Selection(song:Song,kind:Kind,alternate:Song?,back:()->Unit,applySelection:(Map<String,String>,ByteArray?)->Unit) {
    val includeTags = kind == Kind.ALL || kind == Kind.TAGS
    val showLyrics = song.canProvideLyrics && (kind == Kind.ALL || kind == Kind.LYRICS)
    val showPicture = song.canProvideCover && (kind == Kind.ALL || kind == Kind.COVER)
    var checked by remember(song) { mutableStateOf(if (includeTags) song.tags.keys.filterNot { it.endsWith("_ID") }.toSet() else emptySet()) }
    var words by remember(song) { mutableStateOf<Lyrics?>(null) }
    var lyricsError by remember(song) { mutableStateOf<String?>(null) }
    var useWords by remember(song) { mutableStateOf(kind==Kind.LYRICS) }
    var translation by remember(song) { mutableStateOf(true) }
    var roman by remember(song) { mutableStateOf(false) }
    var image by remember(song) { mutableStateOf<ByteArray?>(null) }
    var coverError by remember(song) { mutableStateOf<String?>(null) }
    var coverSource by remember(song) { mutableStateOf(song) }
    var useImage by remember(song) { mutableStateOf(kind==Kind.COVER) }
    LaunchedEffect(song) {
        if (showLyrics) launch {
            try { words=lyrics(song) }
            catch (e:Exception) { report(song.source,"歌词",e);lyricsError=issue(e) }
        }
    }
    LaunchedEffect(coverSource) {
        if (showPicture) try { image=picture(coverSource) }
        catch (e:Exception) { report(coverSource.source,"封面",e);coverError=issue(e) }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        IconButton(onClick=back) { Icon(Icons.Rounded.ArrowBack,"返回结果") }
        Column(Modifier.weight(1f)) {
            Text(song.title,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold)
            Text(song.source.label+" · "+song.artist,maxLines=1,overflow=TextOverflow.Ellipsis,
                style=MaterialTheme.typography.bodySmall)
        }
        FrostButton(enabled=checked.isNotEmpty() || (useImage && image!=null) || (useWords && words!=null),onClick={
            val tags=song.tags.filterKeys { it in checked }.toMutableMap()
            if (useWords) words?.let { tags["LYRICS"]=it.combine(translation,roman) }
            applySelection(tags, image.takeIf { useImage })
        }) { Text("应用所选") }
    }
    LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=24.dp)) {
        item {
            Text("仅填入勾选内容。可以再次搜索，从其他平台补充剩余字段。",style=MaterialTheme.typography.bodySmall,
                color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(vertical=10.dp))
        }
        if (song.source==Provider.SPOTIFY) item {
            val opener=LocalUriHandler.current
            TextButton(onClick={runCatching{opener.openUri("https://open.spotify.com/track/"+song.id)}}){ Text("在 Spotify 中打开 ↗") }
        }
        if (showPicture) item {
            val bytes=image
            if (bytes!=null) {
                CoverPreview(coverSource, bytes, Modifier.fillMaxWidth().height(180.dp))
                Choice("封面 · "+coverSource.source.label,"使用这张封面",useImage) { useImage=it }
            } else {
                Text(coverError ?: "正在读取封面…",modifier=Modifier.padding(vertical=10.dp))
                if (coverError!=null && alternate!=null && coverSource==song)
                    TextButton(onClick={coverError=null;coverSource=alternate}) {
                        Text("查看同曲封面 · "+alternate.source.label)
                    }
            }
        }
        if (showLyrics) item {
            if(song.source==Provider.AMLL && song.altId.isNotBlank())
                Text("逐字歌词 · "+song.altId, style=MaterialTheme.typography.labelMedium)
            val text=words
            if (text!=null) {
                Choice("歌词",text.original.take(480),useWords) { useWords=it }
                if (useWords && text.translation.isNotBlank()) Choice("附加翻译",text.translation.take(300),translation) { translation=it }
                if (useWords && text.romanization.isNotBlank()) Choice("附加音译",text.romanization.take(300),roman) { roman=it }
            } else Text(lyricsError ?: "正在读取歌词…",modifier=Modifier.padding(vertical=10.dp))
        }
        if (includeTags) {
            item {
                TextButton(onClick={
                    checked=if (checked.isEmpty()) song.tags.keys.filterNot { it.endsWith("_ID") }.toSet() else emptySet()
                }) { Text(if (checked.isEmpty()) "勾选常规标签" else "取消标签选择") }
            }
            items(song.tags.toList(),key={ it.first }) { (name,value) ->
                Choice(labels[name] ?: name,value,checked.contains(name)) {
                    checked=if (it) checked+name else checked-name
                }
            }
        }
    }
}

private val thumbnails = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}
private val thumbnailSlots = Semaphore(3)

@Composable
private fun CoverPreview(song: Song, full: ByteArray?, modifier: Modifier) {
    val coverKey = song.cover.ifEmpty { song.source.name + ":" + song.id }
    val bitmap by produceState<Bitmap?>(null, coverKey, full) {
        value = if (full == null) thumbnails.get(coverKey) else null
        if (value != null) return@produceState
        if (full == null) delay(100) // Skip covers that have scrolled out of view.
        value = withContext(Dispatchers.IO) {
            try {
                thumbnailSlots.withPermit {
                    val bytes = full ?: picture(song)
                    val limit = if (full == null) 300 else 720
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    while (maxOf(options.outWidth,options.outHeight) / options.inSampleSize.coerceAtLeast(1) > limit) {
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    }
                    options.inJustDecodeBounds = false
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also {
                        if (full == null) thumbnails.put(coverKey, it)
                    }
                }
            } catch (error: Exception) {
                report(song.source, "预览封面", error)
                null
            }
        }
    }
    bitmap?.let {
        Image(it.asImageBitmap(), "封面预览", modifier, contentScale = if (full == null) ContentScale.Crop else ContentScale.Fit)
    }
}
