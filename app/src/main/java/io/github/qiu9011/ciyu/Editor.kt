package io.github.qiu9011.ciyu

import android.graphics.BitmapFactory
import android.net.Uri
import android.content.Intent
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.qiu9011.ciyu.audio.LoudnessEditor
import io.github.qiu9011.ciyu.lyrics.*
import io.github.qiu9011.ciyu.search.SearchSheet
import com.kyant.taglib.Metadata
import kotlinx.coroutines.*

private val extraNames=mapOf("LYRICS" to "歌词","REPLAYGAIN_TRACK_GAIN" to "单曲增益","REPLAYGAIN_TRACK_PEAK" to "单曲峰值","REPLAYGAIN_ALBUM_GAIN" to "专辑增益","REPLAYGAIN_ALBUM_PEAK" to "专辑峰值")

@Composable private fun Art(data:ByteArray?,size:Int,modifier:Modifier){
    val image by produceState<ImageBitmap?>(null,data,size){
        value=null
        if(data==null)return@produceState
        value=withContext(Dispatchers.Default){
            val o=BitmapFactory.Options().apply{inJustDecodeBounds=true;inSampleSize=1}
            BitmapFactory.decodeByteArray(data,0,data.size,o)
            while(maxOf(o.outWidth,o.outHeight)/o.inSampleSize>size*2)o.inSampleSize*=2
            o.inJustDecodeBounds=false
            BitmapFactory.decodeByteArray(data,0,data.size,o)?.asImageBitmap()
        }
    }
    Box(modifier.clip(RoundedCornerShape(15.dp)).background(Brush.linearGradient(listOf(colors.primaryContainer,colors.secondaryContainer))),contentAlignment=Alignment.Center){
        image?.let{Image(it,"歌曲封面",Modifier.fillMaxSize(),contentScale=if(size>300)ContentScale.Fit else ContentScale.Crop)}
            ?:Icon(Icons.Rounded.MusicNote,"封面操作",tint=colors.primary)
    }
}

@Composable private fun FieldRow(label:String,value:String,modified:Boolean,change:(String)->Unit){
    var focused by remember { mutableStateOf(false) }
    val outline by animateColorAsState(
        if(focused) colors.primary else colors.outlineVariant.copy(.8f), tween(180), label="field outline")
    val caption by animateColorAsState(
        if(focused||modified) colors.primary else colors.onSurfaceVariant, tween(180), label="field caption")
    val shape=RoundedCornerShape(17.dp)
    Row(Modifier.fillMaxWidth().frost(shape)
        .border(1.dp,outline,shape).padding(start=15.dp,end=3.dp),
        verticalAlignment=Alignment.CenterVertically){
        BasicTextField(value,change,Modifier.weight(1f).semantics { contentDescription=label }.onFocusChanged{focused=it.isFocused},singleLine=true,
            textStyle=TextStyle(color=colors.onSurface,fontSize=17.sp,fontWeight=FontWeight.Medium),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Next),
            cursorBrush=SolidColor(colors.primary),decorationBox={inner->
                Column(Modifier.fillMaxWidth().padding(vertical=12.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(label,fontSize=12.sp,lineHeight=16.sp,color=caption,fontWeight=FontWeight.SemiBold)
                        if(modified){
                            Spacer(Modifier.width(5.dp))
                            Box(Modifier.size(5.dp).background(caption,CircleShape))
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    inner()
                }
            })
        IconButton(onClick={change("")},enabled=value.isNotEmpty()){
            Icon(Icons.Rounded.Cancel,"清空"+label,Modifier.size(21.dp),tint=colors.onSurfaceVariant.copy(if(value.isEmpty()).15f else .62f))
        }
    }
}

@Composable private fun SearchBar(term:String,change:(String)->Unit,restore:()->Unit,search:()->Unit){
    val focus=LocalFocusManager.current
    val submit={ focus.clearFocus();search() }
    Row(Modifier.fillMaxWidth().padding(top=8.dp).frost(RoundedCornerShape(19.dp))
        .border(1.dp,colors.outlineVariant,RoundedCornerShape(19.dp)).padding(4.dp),verticalAlignment=Alignment.CenterVertically){
        BasicTextField(term,change,Modifier.weight(1f).padding(horizontal=10.dp).semantics { contentDescription="搜索词" },singleLine=true,
            textStyle=TextStyle(color=colors.onSurface,fontSize=16.sp),cursorBrush=SolidColor(colors.primary),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={submit()}),
            decorationBox={inner->Box(Modifier.fillMaxWidth().heightIn(min=44.dp),contentAlignment=Alignment.CenterStart){
                if(term.isEmpty())Text("输入歌名或艺术家",color=colors.onSurfaceVariant)
                inner()
            }})
        IconButton(onClick=restore){Icon(Icons.Rounded.Restore,"恢复文件名",Modifier.size(20.dp),tint=colors.onSurfaceVariant)}
        IconButton(onClick=submit,modifier=Modifier.size(48.dp).frost(RoundedCornerShape(16.dp),true)){
            Icon(Icons.Rounded.Search,"搜索标签、歌词和封面",tint=colors.primary)
        }
    }
}

@Composable
fun Editor(t:Track,all:List<Track>,exit:()->Unit,changed:(List<Track>)->Unit,
    next: Track? = null, onSwitch: (Track?) -> Unit = {}){
    val focus=LocalFocusManager.current
    val active=LocalPageActive.current
    val tabState=rememberSaveableStateHolder()
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val gate=rememberWriteGate()
    val session=remember(t.uri){LyricSession()}
    val tagScroll=rememberLazyListState()
    var tab by rememberSaveable(t.uri){mutableIntStateOf(0)}
    var term by remember{mutableStateOf(t.base)}
    var query by remember{mutableStateOf<String?>(null)}
    var original by remember{mutableStateOf<Tags?>(null)}
    var warning by remember{mutableStateOf<String?>(null)}
    var edits by remember{mutableStateOf(emptyMap<String,String>())}
    var picture by remember{mutableStateOf<ByteArray?>(null)}
    var remove by remember{mutableStateOf(false)}
    var covers by remember{mutableStateOf(false)}
    var dialog by remember{mutableStateOf("")}
    var saving by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var reload by remember{mutableIntStateOf(0)}
    var albumTags by remember{mutableStateOf<Map<Uri,Map<String,String>>?>(null)}
    var albumDigests by remember{mutableStateOf<Map<Uri,ByteArray>?>(null)}
    var digest by remember{mutableStateOf<ByteArray?>(null)}
    var locked by remember{mutableStateOf(emptySet<String>())}
    var overwrite by remember{mutableStateOf<Map<String,String>?>(null)}
    val tags=original?.text.orEmpty()
    val cover=if(remove)null else picture?:original?.cover?.data
    val dirty=edits.isNotEmpty()||picture!=null||remove
    fun edit(map:Map<String,String>){
        edits=(edits+map).filter{(k,v)->tags[k].orEmpty()!=v}
    }
    fun back(){
        when {
            session.editing -> session.edit = null
            saving -> return
            dirty -> dialog = "leave"
            else -> exit()
        }
    }
    fun problem(stage:String,e:Exception){if(e is CancellationException)throw e;Diagnostics.report(stage,e);error=e.notice()}
    val blocked = dirty || session.editing || saving
    val external = ctx is SongDetailActivity
    BackHandler(active && blocked) { back() }
    // Unedited external launches use the system's cross-activity back preview.
    val gesture = Modifier.backGesture(!blocked && !external, ::back)
    LaunchedEffect(next, active) {
        if (!active || next == null) return@LaunchedEffect
        when {
            saving || session.editing || original == null -> {
                onSwitch(null)
                ctx.tell("请先完成当前编辑")
            }
            dirty -> dialog = "switch"
            else -> onSwitch(next)
        }
    }
    LaunchedEffect(t.uri,reload){
        try{
            original=withContext(Dispatchers.IO){ctx.readTags(t.uri)};warning=null
            digest=withContext(Dispatchers.IO){ctx.fileHash(t.uri)}
        }
        catch(e:Exception){
            if(e is CancellationException)throw e
            Diagnostics.report("读取标签",e)
            warning="标签读取受限，可试听、搜索和导出歌词"
            original=Tags(Metadata(hashMapOf(),emptyArray()),t.duration)
        }
    }
    val album=remember(all,t,original){
        val name=tags["ALBUM"]?.ifBlank{null}?:t.album
        val artist=tags["ALBUMARTIST"]?.ifBlank{null}?:t.artist
        val group=all.filter{item->item.uri==t.uri || when{
            t.albumId>0 -> item.albumId==t.albumId && name.isNotBlank() && name!="<unknown>"
            name.isBlank() -> false
            else -> item.album==name && (item.artist==artist||item.folder==t.folder)
        }}
        (listOf(t)+group).distinctBy{it.uri}
    }
    var exportBytes by remember{mutableStateOf<ByteArray?>(null)}
    val export=rememberLauncherForActivityResult(CreateDocument("image/*")){u->
        val data=exportBytes;exportBytes=null
        if(u!=null&&data!=null)scope.launch{
            try{withContext(Dispatchers.IO){
                ctx.contentResolver.openOutputStream(u,"wt")!!.use{it.write(data)}
                check(ctx.contentResolver.openInputStream(u)!!.use{it.readBytes()}.contentEquals(data)){"图片导出校验失败"}
            };ctx.tell("原图已保存")}
            catch(e:Exception){problem("导出封面",e)}
        }
    }
    val pick=rememberLauncherForActivityResult(OpenDocument()){u->
        if(u!=null)scope.launch{
            try{picture=withContext(Dispatchers.IO){ctx.readImage(u)};remove=false}
            catch(e:Exception){problem("导入封面",e)}
        }
    }
    fun save(destination:Uri?=null){
        val baseline=original?:return
        if(saving)return
        saving=true
        scope.launch {
            try{
                val result=withContext(Dispatchers.IO){
                    ctx.writeTags(t,baseline,edits,picture,remove,destination,digest)
                }
                if(destination==null){
                    original=result;edits=emptyMap();locked=emptySet();remove=false;picture=null
                    digest=withContext(Dispatchers.IO){ctx.fileHash(t.uri)}
                    changed(listOf(t.copy(title=result.text["TITLE"].orEmpty(),artist=result.text["ARTIST"].orEmpty(),
                        album=result.text["ALBUM"].orEmpty(),modified=System.currentTimeMillis()/1000)))
                    ctx.tell("标签与音轨已校验，保存成功")
                }else ctx.tell("副本已保存，原文件未修改")
            }catch(e:Exception){problem("保存歌曲",e)}
            finally{saving=false}
        }
    }
    val copy=rememberLauncherForActivityResult(CreateDocument("audio/*")){u->if(u!=null)save(u)}
    fun launchSearch(){if(term.isBlank())ctx.tell("请输入搜索词")else query=term.trim()}
    if(original==null){Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){CircularProgressIndicator()};return}
    val ime = keyboardVisible()
    val large = LocalDensity.current.fontScale >= 1.45f
    val pageHeading = listOf("编辑标签","逐句校时","整曲响度")[tab]
    BoxWithConstraints(gesture.fillMaxSize().semantics { paneTitle=pageHeading }.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.isCtrlPressed && event.key == Key.S && !session.editing && !saving) {
            if (dirty) dialog="save" else ctx.tell("还没有修改")
            true
        } else false
    }) {
        val short = maxHeight < 420.dp
        val coverSpace = maxHeight >= 530.dp
        val tight = maxWidth < 340.dp || large
        Column(Modifier.fillMaxSize().padding(horizontal=if(tight) 10.dp else 16.dp)){
            if (session.edit !is LyricEdit.Raw && !(ime && short)) Row(Modifier.fillMaxWidth().heightIn(min=52.dp), verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick={focus.clearFocus();back()},
                    contentPadding=PaddingValues(horizontal=4.dp)){
                    Icon(Icons.Rounded.ChevronLeft,if(tight) "返回" else null)
                    if (!tight) Text(if (external) "返回" else "曲库")
                }
                Text(pageHeading,Modifier.weight(1f).semantics { heading() },maxLines=1,overflow=TextOverflow.Ellipsis,
                    textAlign=TextAlign.Center,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                if (!session.editing && !ime && (!coverSpace || (large && tab==1))) {
                    IconButton({ covers=true }) { Icon(Icons.Rounded.Image,"歌曲封面") }
                }
                TextButton(onClick={if(dirty)dialog="save" else ctx.tell("还没有修改")},enabled=!saving && !session.editing,
                    contentPadding=PaddingValues(horizontal=6.dp)){
                    if(!tight) Icon(Icons.Rounded.Check,null,Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("保存")
                }
            }
            val showCover = !session.editing && !ime
            if (showCover && coverSpace && !(large && tab==1)) Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                Art(cover,180,Modifier.size(64.dp).clickable{covers=true})
                Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                    Text((edits["TITLE"]?:tags["TITLE"]).orEmpty().ifBlank{t.base},maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=18.sp,fontWeight=FontWeight.Bold)
                    Text((edits["ARTIST"]?:tags["ARTIST"]).orEmpty().ifBlank{"未知艺术家"}+" · "+t.ext.uppercase()+" · "+formatTime(original!!.duration.takeIf{it>0}?:t.duration),fontSize=13.sp,color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                FilledTonalIconButton(onClick={covers=true}){Icon(Icons.Rounded.Image,"查看和提取封面",tint=colors.primary)}
            }
            val navigation: @Composable () -> Unit = {
                if (!session.editing && !ime) Row(
                    Modifier.fillMaxWidth().padding(vertical = if (short) 4.dp else 10.dp).frost().padding(4.dp)
                ){
                    listOf("标签","歌词","响度").forEachIndexed{i,label->
                        val bg by animateColorAsState(if(i==tab)colors.primary.copy(alpha=.80f) else Color.Transparent,tween(220),label="tab background")
                        val fg by animateColorAsState(if(i==tab)colors.onPrimary else colors.onSurfaceVariant,tween(180),label="tab content")
                        val icon=when(i){0->Icons.Rounded.Label;1->Icons.Rounded.Lyrics;else->Icons.Rounded.Equalizer}
                        Surface(selected=i==tab,onClick={if(i!=tab) { focus.clearFocus(); tab=i }},color=bg,shape=CircleShape,modifier=Modifier.weight(1f)){
                            Row(Modifier.heightIn(min=48.dp),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
                                if (!tight) {
                                    Icon(icon,null,Modifier.size(19.dp),tint=fg)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(label,color=fg,fontWeight=if(tab==i)FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            PageChange(tab, Modifier.weight(1f).fillMaxWidth(), order={it}) { page ->
                tabState.SaveableStateProvider(page) {
                    if (page == 1) {
                        LyricsEditor(t.uri, edits["LYRICS"] ?: tags["LYRICS"].orEmpty(), { value ->
                            locked = locked + "LYRICS"
                            edit(mapOf("LYRICS" to value))
                        }, session)
                    } else {
                        if (page == 0) Column(Modifier.fillMaxSize()) {
                            val keys=fields.keys+extraNames.keys.filter{it!="LYRICS"&&(it in tags||it in edits)}
                            LazyColumn(Modifier.weight(1f),state=tagScroll,verticalArrangement=Arrangement.spacedBy(9.dp),contentPadding=PaddingValues(bottom=16.dp)){
                                item(key="search") {
                                    SearchBar(term,{term=it},{term=t.base},{launchSearch()})
                                    warning?.let{Text(it,color=colors.error,style=MaterialTheme.typography.bodySmall)}
                                }
                                items(keys.toList(),key={it}){k->
                                    FieldRow(fields[k]?:extraNames[k]?:k,edits[k]?:tags[k].orEmpty(),k in edits){
                                        locked=locked+k;edit(mapOf(k to it))
                                    }
                                }
                                item{Text(t.name,color=colors.onSurfaceVariant,fontSize=12.sp)}
                            }
                        } else {
                            LoudnessEditor(t.uri,remember(album){album.map{it.uri}},onGainTags={edit(it);ctx.tell("已加入本次编辑，点保存写入增益")},onAlbumTags={changes,hashes->
                                if(dirty)ctx.tell("请先保存当前歌曲的修改")else gate(album){albumDigests=hashes;albumTags=changes}
                            })
                        }
                    }
                }
            }
            navigation()
        }
    }
    query?.let{q->SearchSheet(q,{query=null}){values,art->
        val valid=values.filterValues{it.isNotBlank()}
        edit(valid.filterKeys{it !in locked})
        overwrite=valid.filterKeys{it in locked}.takeIf{it.isNotEmpty()}
        if(art!=null){picture=art;remove=false}
    }}
    overwrite?.let{values->CiyuDialog(onDismissRequest={overwrite=null},title={Text("替换手动编辑的内容？")},
        text={Text(values.keys.joinToString("、"){fields[it]?:extraNames[it]?:it})},
        confirmButton={TextButton({edit(values);overwrite=null}){Text("替换")}},
        dismissButton={TextButton({overwrite=null}){Text("保留手动编辑")}})}
    albumTags?.let{m->BatchSheet(album.filter{it.uri in m},m,{albumTags=null},albumDigests=albumDigests){changes->changed(changes);reload++}}
    if(covers)CiyuDialog(onDismissRequest={covers=false},title={Text("歌曲封面")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            Art(cover,900,Modifier.fillMaxWidth().height(226.dp))
            val pics=original?.raw?.pictures.orEmpty()
            pics.forEachIndexed{i,p->
                TextButton(onClick={
                    covers=false;exportBytes=p.data
                    val ext=runCatching{imageType(p.data).substringAfter('/').replace("jpeg","jpg")}.getOrDefault("bin")
                    export.launch(t.base+"-封面"+(i+1)+"."+ext)
                }){Text("原图无损提取 · "+(i+1)+"  "+p.pictureType+"  "+p.data.size/1024+" KB")}
            }
            TextButton({covers=false;pick.launch(arrayOf("image/png","image/jpeg"))}){Text("从本地选择图片")}
            TextButton({covers=false;tab=0;launchSearch()}){Text("按当前搜索词查找")}
            if(cover!=null)TextButton({picture=null;remove=original?.cover!=null;covers=false}){Text("移除当前封面",color=colors.error)}
        }
    },confirmButton={TextButton({covers=false}){Text("完成")}})
    if(dialog=="switch" && next!=null) CiyuDialog(
        onDismissRequest={dialog="";onSwitch(null)}, title={Text("切换歌曲？")},
        text={Text("当前歌曲的修改尚未保存。放弃修改并打开「"+next.display+"」？",Modifier.verticalScroll(rememberScrollState()))},
        confirmButton={TextButton({dialog="";onSwitch(next)}) { Text("放弃并切换") }},
        dismissButton={TextButton({dialog="";onSwitch(null)}) { Text("继续编辑") }}
    ) else if(dialog.isNotEmpty())CiyuDialog(onDismissRequest={dialog=""},title={Text(if(dialog=="leave")"有未保存的修改" else "确认保存")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            Text(t.name,fontWeight=FontWeight.Bold)
            edits.forEach{(k,v)->Text((fields[k]?:extraNames[k]?:k)+"  ·  "+v.ifBlank{"清空"},maxLines=2,overflow=TextOverflow.Ellipsis)}
            if(remove||picture!=null)Text(if(remove)"移除封面" else "替换封面")
            Text("写入前先校验副本。成功后不保留旧版本。",style=MaterialTheme.typography.bodySmall)
            TextButton({dialog="";copy.launch(t.base+"-编辑版."+t.ext)}){Text("另存副本")}
        }},confirmButton={TextButton({dialog="";gate(listOf(t)){save()}}){Text("写入原文件")}},
        dismissButton={if(dialog=="leave")TextButton({dialog="";exit()}){Text("放弃修改")}else TextButton({dialog=""}){Text("取消")}})
    if(saving)CiyuDialog(onDismissRequest={},title={Text("正在校验并保存")},text={LinearProgressIndicator(Modifier.fillMaxWidth())},confirmButton={})
    error?.let{message->CiyuDialog(onDismissRequest={error=null},title={Text("操作未完成")},text={Text(message)},confirmButton={TextButton({error=null}){Text("知道了")}})}
}
