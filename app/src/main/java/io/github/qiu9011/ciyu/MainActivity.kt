package io.github.qiu9011.ciyu

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.*
import android.widget.Toast
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.qiu9011.ciyu.search.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.qiu9011.ciyu.search.SourceSettings
import kotlinx.coroutines.*

class MainActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Diagnostics.initialize(applicationContext)
        io.github.qiu9011.ciyu.search.CatalogDns.init(applicationContext)
        setContent { Ciyu() }
    }
}

private val day=lightColorScheme(
    primary=Color(0xff00694e),onPrimary=Color.White,primaryContainer=Color(0xffcef2dc),onPrimaryContainer=Color(0xff00513b),
    secondary=Color(0xff21698d),secondaryContainer=Color(0xffd5ebfa),onSecondaryContainer=Color(0xff154765),
    background=Color(0xfff4faf6),surface=Color(0xfff7fcf8),onSurface=Color(0xff123a2f),onBackground=Color(0xff123a2f),
    onSurfaceVariant=Color(0xff4c695e),surfaceContainer=Color(0xffeaf6ef),surfaceContainerLow=Color(0xfff1faf4),
    surfaceContainerHigh=Color(0xffe3f1ea),surfaceContainerHighest=Color(0xffdcece4),
    outlineVariant=Color(0xffcde1d6),outline=Color(0xff729886)
)
private val night=darkColorScheme(
    primary=Color(0xff87e5b9),onPrimary=Color(0xff043b2b),primaryContainer=Color(0xff184c3a),onPrimaryContainer=Color(0xffb2ffda),
    secondary=Color(0xff90d5ff),secondaryContainer=Color(0xff143c50),onSecondaryContainer=Color(0xffb5eaff),
    background=Color(0xff0c1d19),surface=Color(0xff10251f),onSurface=Color(0xffe1f4ea),onBackground=Color(0xffe1f4ea),
    onSurfaceVariant=Color(0xffb0c9bc),surfaceContainer=Color(0xff19332a),surfaceContainerHigh=Color(0xff213d34),
    surfaceContainerHighest=Color(0xff27483a),surfaceContainerLow=Color(0xff142e25),outlineVariant=Color(0xff365349)
)
val colors @Composable get()=MaterialTheme.colorScheme
fun Context.tell(message:String)=Toast.makeText(this,message,Toast.LENGTH_LONG).show()
val audioPermission get()=if(Build.VERSION.SDK_INT>=33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
fun Ciyu(external: (@Composable () -> Unit)? = null){
    val ctx=LocalContext.current
    val prefs=remember{ctx.getSharedPreferences("settings",0)}
    var theme by remember{mutableIntStateOf(prefs.getInt("theme",0))}
    val dark=if(theme==0)isSystemInDarkTheme() else theme==2
    LaunchedEffect(dark){
        (ctx as? ComponentActivity)?.enableEdgeToEdge(statusBarStyle=SystemBarStyle.auto(0,0){dark},navigationBarStyle=SystemBarStyle.auto(0,0){dark})
    }
    MaterialTheme(colorScheme=if(dark)night else day){
        val scheme=colors
        val mist = rememberGraphicsLayer()
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, LocalMist provides mist) {
            Box(Modifier.fillMaxSize().mistBackground(mist)){
                WindowWorkspace(single = external != null) { layout ->
                    if (external != null) external()
                    else Home(layout, theme) { theme=it; prefs.edit().putInt("theme",it).apply() }
                }
            }
        }
    }
}

@Composable
fun rememberWriteGate(): (List<Track>,()->Unit)->Unit {
    val ctx=LocalContext.current
    var pending by remember{mutableStateOf<(() -> Unit)?>(null)}
    val grant=rememberLauncherForActivityResult(StartIntentSenderForResult()){
        val run=pending;pending=null
        if(it.resultCode==android.app.Activity.RESULT_OK)run?.invoke() else ctx.tell("写入已取消，原文件未修改")
    }
    return {list,action->
        val uris=list.map{it.uri}.filter{it.authority=="media" &&
            ctx.checkUriPermission(it,android.os.Process.myPid(),android.os.Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED}.distinct()
        if(uris.isEmpty()||Environment.isExternalStorageManager())action()
        else if(uris.size>2000)ctx.tell("请分批选择，每次不超过 2000 首")
        else try{
            val sender=MediaStore.createWriteRequest(ctx.contentResolver,uris).intentSender
            pending=action
            grant.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
        }catch(e:Exception){pending=null;Diagnostics.report("申请写入",e);ctx.tell(e.notice())}
    }
}
private sealed interface Destination {
    data class Song(val track: Track) : Destination
    data class Setting(val id: Int) : Destination
    data class Overview(val settings: Boolean) : Destination
}

@Composable private fun Home(layout: Workspace, theme:Int,onTheme:(Int)->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val gate=rememberWriteGate()
    var settings by rememberSaveable { mutableStateOf(false) }
    var detail by rememberSaveable { mutableIntStateOf(0) }
    var current by remember{mutableStateOf<Track?>(null)}
    var media by remember{mutableStateOf(emptyList<Track>())}
    var manual by remember{mutableStateOf(emptyList<Track>())}
    val tracks=remember(media,manual){
        if(manual.isEmpty()) media else if(media.isEmpty()) manual else (manual+media).distinctBy{it.uri}
    }
    var selected by remember{mutableStateOf(emptySet<Uri>())}
    var batch by remember{mutableStateOf<List<Track>?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var loading by remember{mutableStateOf(false)}
    var hasPermission by remember{mutableStateOf(false)}
    var importsInProgress by remember{mutableIntStateOf(0)}
    val state=rememberLazyListState()
    val focus = LocalFocusManager.current
    var next by remember { mutableStateOf<Track?>(null) }
    fun open(item: Track) {
        if (item.uri == current?.uri || batch != null) return
        focus.clearFocus()
        settings = false
        detail = 0
        selected = emptySet()
        if (current == null) current = item else next = item
    }
    fun permissions(){
        val available=Environment.isExternalStorageManager()||ctx.checkSelfPermission(audioPermission) == PackageManager.PERMISSION_GRANTED
        if(available!=hasPermission)hasPermission=available
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){permissions()}
    LaunchedEffect(hasPermission,refresh){
        if(!hasPermission){media=emptyList();return@LaunchedEffect}
        loading=true
        try{media=withContext(Dispatchers.IO){ctx.mediaTracks().distinctBy{it.uri}}}
        catch(e:Exception){if(e is CancellationException)throw e;Diagnostics.report("扫描曲库",e);ctx.tell(e.notice())}
        finally{loading=false}
    }
    val permission=rememberLauncherForActivityResult(RequestPermission()){permissions();if(!it)ctx.tell("仍可使用系统选择器打开歌曲")}
    fun importFiles(uris:List<Uri>,dir:Boolean){
        if(uris.isEmpty())return
        scope.launch {
            importsInProgress++
            try{
                val items=withContext(Dispatchers.IO){
                    uris.flatMap{u->
                        ensureActive()
                        if(dir)ctx.treeTracks(u)else listOf(ctx.openTrack(u))
                    }
                }
                manual=(items+manual).distinctBy{it.uri}
                if(!dir&&items.size==1)open(items.first())
                if(items.isEmpty())ctx.tell("所选目录未找到音乐")
                if(dir&&items.isNotEmpty()){
                    val enriched=withContext(Dispatchers.IO){
                        items.associateWith { t ->
                            ensureActive()
                            runCatching{ctx.readTags(t.uri,false)}.getOrNull()?.let{m->
                                t.copy(title=m.text["TITLE"].orEmpty(),artist=m.text["ARTIST"].orEmpty(),
                                    album=m.text["ALBUM"].orEmpty(),duration=m.duration)
                            }?:t
                        }
                    }
                    manual=manual.map{enriched[it]?:it}
                }
            }catch(e:Exception){
                if(e is CancellationException)throw e
                Diagnostics.report("打开歌曲",e);ctx.tell(e.notice())
            }finally{importsInProgress--}
        }
    }
    val picker=rememberLauncherForActivityResult(OpenMultipleDocuments()){importFiles(it,false)}
    val tree=rememberLauncherForActivityResult(OpenDocumentTree()){if(it!=null)importFiles(listOf(it),true)}
    fun changed(changes:List<Track>){
        LibraryIndex.invalidate(changes.map { it.uri })
        val mapped=changes.associateBy{it.uri}
        manual=manual.map{mapped[it.uri]?:it}
        media=media.map{mapped[it.uri]?:it}
        refresh++
    }
    val split = layout.split
    val recent by produceState(emptyList<Track>(), tracks, split) {
        value = if (split) withContext(Dispatchers.Default) {
            tracks.sortedByDescending { it.added }.take(8)
        } else emptyList()
    }
    val destination = when {
        current != null -> Destination.Song(checkNotNull(current))
        settings && detail != 0 -> Destination.Setting(detail)
        else -> Destination.Overview(split && settings)
    }
    val overview = destination is Destination.Overview
    val masterActive = split || overview
    val dockVisible = current == null && (split || overview) && selected.isEmpty() && batch == null
    BackHandler(current == null && (settings || selected.isNotEmpty())) {
        when {
            detail != 0 -> detail = 0
            settings -> settings = false
            else -> selected = emptySet()
        }
    }
    fun switchPage(value: Boolean) {
        if (value == settings || !dockVisible) return
        focus.clearFocus()
        detail = 0
        settings = value
    }
    val imeVisible = keyboardVisible()
    val showDock = dockVisible && !imeVisible
    val compactHeight = layout.list.height < 480 && layout.list.width >= 600
    val rail = compactHeight && !split
    Box(Modifier.inPane(layout.list)) {
        HomePage(masterActive, -1) {
            Box(Modifier.fillMaxSize().padding(start = if (rail && dockVisible) 76.dp else 0.dp)) {
                HomePage(!settings, -1) {
                    LibraryScreen(tracks,state,loading||importsInProgress>0,hasPermission,selected,
                        onPermission={permission.launch(audioPermission)},
                        onFile={picker.launch(arrayOf("audio/*","application/ogg","audio/x-ape"))},
                        onTree={tree.launch(null)},onRefresh={refresh++},
                        onOpen=::open,onSelection={ if (current == null) selected=it },
                        activeTrack=current?.uri, paneWidth=layout.list.width.dp,
                        short=layout.list.height < 360 || imeVisible, dock = !rail && dockVisible,
                        onBatch={val group=tracks.filter{it.uri in selected};if(group.isNotEmpty())gate(group){batch=group}})
                }
                HomePage(settings, 1) {
                    Preferences(theme, onTheme, 0, detail, !rail) { focus.clearFocus(); detail=it }
                }
            }
            if (showDock) {
                if (rail) NavigationRail(settings, ::switchPage)
                else Dock(Modifier.align(Alignment.BottomCenter).padding(bottom=12.dp),settings,::switchPage)
            }
        }
    }
    layout.detail?.let { second ->
        Box(Modifier.inPane(second).padding(4.dp).frost(RoundedCornerShape(30.dp)))
    }
    PageChange(destination, Modifier.inPane(layout.detail ?: layout.list), order = {
        when (it) {
            is Destination.Overview -> if (it.settings) 0 else -1
            is Destination.Setting -> it.id
            is Destination.Song -> 1
        }
    }) { screen ->
        when (screen) {
            is Destination.Overview -> if (split) {
                if (screen.settings) SettingsOverview { detail=it }
                else LibraryOverview(recent, selected.size, ::open)
            }
            is Destination.Setting -> Preferences(theme, onTheme, screen.id, screen.id, false) { detail=it }
            is Destination.Song -> Editor(screen.track, tracks,
                exit={ current=null; next=null }, changed=::changed,
                next=next, onSwitch={ item -> next=null; if (item != null) current=item })
        }
    }
    batch?.let{group->BatchSheet(group,null,{batch=null;selected=emptySet()},
        onRenamed={old,new->manual=manual.map{if(it.uri==old)new else it}}){changed(it)}}
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun keyboardVisible() = WindowInsets.isImeVisible ||
    WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0

@Composable private fun Preferences(theme:Int,onTheme:(Int)->Unit,detail:Int,selected:Int,dock:Boolean,onDetail:(Int)->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var debug by remember{mutableStateOf(false)}
    val logs by Diagnostics.log.collectAsState()
    var recovery by remember{mutableStateOf<java.io.File?>(null)}
    var all by remember{mutableStateOf(Environment.isExternalStorageManager())}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){all=Environment.isExternalStorageManager()}
    LaunchedEffect(detail){if(detail==0) recovery=withContext(Dispatchers.IO){ctx.pendingFile()}}
    val restore=rememberLauncherForActivityResult(CreateDocument("application/octet-stream")){u->
        if(u!=null)scope.launch{try{withContext(Dispatchers.IO){ctx.exportRecovery(u)}; recovery=null;ctx.tell("原件已导出")}
        catch(e:Exception){Diagnostics.report("导出原件",e);ctx.tell(e.notice())}}
    }

    val mainScroll=rememberScrollState()
    val audio=ctx.checkSelfPermission(audioPermission) == PackageManager.PERMISSION_GRANTED
    var count by remember { mutableIntStateOf(Provider.entries.count { it.enabled(ctx) }) }
    if (detail == 0) DisposableEffect(ctx) {
        val prefs = ctx.getSharedPreferences("providers", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            count = Provider.entries.count { it.enabled(ctx) }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val title=listOf("设置","搜索源","网络连接","开发者模式","外部插件")[detail]
    Column(Modifier.fillMaxSize().then(if(detail==0)Modifier else Modifier.backGesture(true){onDetail(0)})
        .padding(horizontal=18.dp).semantics { paneTitle=title }){
        Row(Modifier.fillMaxWidth().heightIn(min=64.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(10.dp)){
            if(detail==0) AudioMark()
            else IconButton({onDetail(0)},Modifier.frost()) {Icon(Icons.Rounded.ChevronLeft,"返回设置")}
            Text(title,Modifier.semantics { heading() },fontWeight=FontWeight.Bold,fontSize=if(detail==0)28.sp else 23.sp)
        }
        Column(Modifier.fillMaxSize().verticalScroll(mainScroll)
                .padding(top=5.dp,bottom=if(dock)105.dp else 20.dp),verticalArrangement=Arrangement.spacedBy(15.dp)){
                when(detail){
                    0 -> {
                        GlassPanel {
                            Text("外观",fontWeight=FontWeight.SemiBold,style=MaterialTheme.typography.titleMedium)
                            Row(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                listOf("跟随系统","绿野","竹林").forEachIndexed { i,label ->
                                    val active=theme==i
                                    val shape=RoundedCornerShape(19.dp)
                                    Column(Modifier.weight(1f).frost(shape,active).clip(shape)
                                        .selectable(active,role=Role.RadioButton){onTheme(i)}.padding(5.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                        val shades=when(i) {
                                            1->listOf(Color(0xff8de0bf),Color(0xffe2fcf1),Color(0xffa8dafe))
                                            2->listOf(Color(0xff316d62),Color(0xff102e29),Color(0xff25506b))
                                            else->listOf(Color(0xffcaefde),Color(0xff99cfe4),Color(0xff244c46))
                                        }
                                        Box(Modifier.fillMaxWidth().height(65.dp).clip(RoundedCornerShape(14.dp))
                                            .background(Brush.linearGradient(shades))){
                                            Column(Modifier.align(Alignment.BottomStart).padding(9.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                                                Box(Modifier.size(16.dp).background(Color.White.copy(.72f),CircleShape))
                                                Box(Modifier.width(36.dp).height(4.dp).background(Color.White.copy(.76f),CircleShape))
                                                Box(Modifier.width(21.dp).height(4.dp).background(Color.White.copy(.46f),CircleShape))
                                            }
                                            if(active) Icon(Icons.Rounded.Check,null,Modifier.align(Alignment.TopEnd).padding(5.dp)
                                                .background(Color.White.copy(.9f),CircleShape).padding(3.dp).size(15.dp),tint=Color(0xff125742))
                                        }
                                        Text(label,Modifier.padding(vertical=5.dp),style=MaterialTheme.typography.labelLarge,
                                            color=if(active)colors.primary else colors.onSurface,fontWeight=if(active)FontWeight.Bold else FontWeight.Normal)
                                    }
                                }
                            }
                        }
                        recovery?.let{f->FrostButton(onClick={restore.launch("原件."+f.extension)}){Text("上次写入中断 · 导出原件")}}
                        GlassPanel {
                            SettingRow(Icons.Rounded.TravelExplore,"搜索源","内置 $count / ${Provider.entries.size} · 主备检测与 Spotify 授权",selected==1){onDetail(1)}
                            DividerLine()
                            SettingRow(Icons.Rounded.Extension,"外部插件","导入 JavaScript 或 ZIP 搜索源",selected==4){onDetail(4)}
                            DividerLine()
                            SettingRow(Icons.Rounded.Wifi,"网络连接",listOf(if(CatalogDns.wifiOnly)"仅 Wi-Fi 直连" else "跟随系统网络",
                                if(CatalogDns.enabled)"备用解析已开" else "系统解析").joinToString(" · "),selected==2){onDetail(2)}
                        }
                        GlassPanel {
                            SettingRow(Icons.Rounded.FolderOpen,"所有文件访问权限",
                                if(all)"已开启 · 可批量处理本地文件" else if(audio)"已授权曲库 · 可选开启全部文件" else "未开启 · 仍可手动选择文件"){
                                try{ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+ctx.packageName)))}
                                catch(e:Exception){runCatching{ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))}.onFailure{ctx.tell("请在系统设置中管理文件权限")}}
                            }
                            DividerLine()
                            SettingRow(Icons.Rounded.Code,"开发者模式","本机错误诊断 · ${logs.size} 条",selected==3){onDetail(3)}
                        }
                        Text("词屿  "+BuildConfig.VERSION_NAME+"   ·   TagLib",Modifier.align(Alignment.CenterHorizontally),
                            color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                    }
                    4 -> PluginSettings()
                    1,2 -> SourceSettings(networkOnly=detail==2)
                    3 -> GlassPanel {
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text("显示本机错误",Modifier.weight(1f));GlassSwitch(debug,{debug=it})
                        }
                        if(debug){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Text("最近 "+logs.size+" 条",Modifier.weight(1f))
                                TextButton({ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("词屿诊断",logs.joinToString("\n---\n")))}){Text("复制")}
                                TextButton({Diagnostics.clear()}){Text("清除")}
                            }
                            logs.forEach{entry->Text(entry,fontSize=12.sp,lineHeight=17.sp);HorizontalDivider()}
                        }
                    }
                }
            }
    }
}

@Composable private fun DividerLine() = HorizontalDivider(Modifier.padding(start=54.dp),color=colors.onSurface.copy(alpha=.09f))

@Composable
private fun SettingRow(icon:ImageVector,label:String,subtitle:String,chosen:Boolean=false,open:()->Unit){
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .background(if(chosen) colors.primaryContainer else Color.Transparent)
        .semantics { selected=chosen }.clickable(onClick=open).padding(vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Box(Modifier.size(42.dp).frost(RoundedCornerShape(15.dp),true),contentAlignment=Alignment.Center){
            Icon(icon,null,Modifier.size(23.dp),tint=colors.primary)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(label,fontWeight=FontWeight.SemiBold)
            Text(subtitle,style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight,null,tint=colors.onSurfaceVariant)
    }
}

@Composable
private fun BoxScope.NavigationRail(settings: Boolean, select: (Boolean) -> Unit) {
    Column(Modifier.align(Alignment.CenterStart).padding(start=6.dp).width(68.dp)
        .frost(RoundedCornerShape(26.dp)).selectableGroup().verticalScroll(rememberScrollState()).padding(4.dp),
        horizontalAlignment=Alignment.CenterHorizontally) {
        listOf("曲库", "设置").forEachIndexed { i, label ->
            val chosen = settings == (i == 1)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(if (chosen) colors.primaryContainer else Color.Transparent)
                .selectable(chosen, role=Role.Tab) { select(i == 1) }.padding(vertical=12.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Icon(if (i == 0) Icons.Rounded.LibraryMusic else Icons.Rounded.Tune, null, tint=colors.primary)
                Text(label, style=MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun LibraryOverview(recent: List<Track>, selected: Int, open: (Track) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=24.dp),
        contentPadding=PaddingValues(vertical=24.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            Icon(Icons.Rounded.LibraryMusic,null,Modifier.size(40.dp),tint=colors.primary)
            Text(if (selected>0) "已选 $selected 首" else if (recent.isEmpty()) "歌曲编辑" else "最近添加",
                Modifier.padding(top=12.dp).semantics { heading() }, style=MaterialTheme.typography.headlineSmall,
                fontWeight=FontWeight.Bold)
            Text(if (selected>0) "点「批量编辑」预览标签或文件名的改动。"
                else "选择歌曲，编辑标签、校准歌词时间或测量响度。", Modifier.padding(vertical=8.dp),
                color=colors.onSurfaceVariant)
        }
        if (selected==0) items(recent,key={it.uri.toString()}) { item ->
            Row(Modifier.fillMaxWidth().frost(RoundedCornerShape(18.dp)).clickable { open(item) }.padding(14.dp),
                verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.MusicNote,null,tint=colors.primary)
                Column(Modifier.weight(1f)) {
                    Text(item.display,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
                    Text(item.artist.ifBlank { "未知艺术家" },maxLines=1,overflow=TextOverflow.Ellipsis,
                        style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                }
                Icon(Icons.Rounded.ChevronRight,null)
            }
        }
    }
}

@Composable
private fun SettingsOverview(open: (Int) -> Unit) {
    val context=LocalContext.current
    val sources=remember { Provider.entries.filter { it.enabled(context) } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(26.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Icon(Icons.Rounded.TravelExplore,null,Modifier.size(42.dp),tint=colors.primary)
        Text("已启用的搜索源",Modifier.semantics { heading() },style=MaterialTheme.typography.headlineSmall,
            fontWeight=FontWeight.Bold)
        Text(sources.joinToString("  ·  ") { it.label }.ifBlank { "暂无启用的内置搜索源" })
        FrostButton({open(1)}) { Text("管理搜索源") }
        HorizontalDivider()
        Text("外部插件",style=MaterialTheme.typography.titleMedium)
        Text("可从本机导入 JavaScript 或 ZIP。新插件默认关闭，确认来源可信后再启用。",
            color=colors.onSurfaceVariant)
        OutlinedButton({open(4)}) { Text("管理插件") }
    }
}
