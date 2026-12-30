package io.github.qiu9011.ciyu.search

import io.github.qiu9011.ciyu.CiyuDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import io.github.qiu9011.ciyu.*
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable internal fun PluginSettings() {
    val context = LocalContext.current
    val store = remember { PluginStore(context) }
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(emptyList<PluginPackage>()) }
    var pending by remember { mutableStateOf(emptyList<PluginPackage>()) }
    var remove by remember { mutableStateOf<PluginPackage?>(null) }
    var settings by remember { mutableStateOf<PluginPackage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    fun update(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                status = withContext(Dispatchers.IO) { block() }
                installed = withContext(Dispatchers.IO) { store.list() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                status = (e as? RemoteIssue)?.reason ?: "操作失败，请检查文件、插件清单与脚本格式"
            } finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { update { "" } }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) update {
            val name = DocumentFile.fromSingleUri(context,uri)?.name ?: "外部脚本"
            val packages = context.contentResolver.openInputStream(uri)!!.use { unpackPlugin(name,it) }
            withContext(Dispatchers.Main) { pending = packages }
            ""
        }
    }
    GlassPanel {
        Text("JavaScript 搜索源",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
        Text("支持单个 JS、Lyrico 插件 ZIP 和合集。启用后，插件会收到手动搜索或批量匹配的关键词，并可联网。请只导入可信来源。",style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        FrostButton({ picker.launch(arrayOf("*/*")) },Modifier.fillMaxWidth(),enabled=!busy) { Text("导入本地插件") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) Text(status, color=colors.primary,style=MaterialTheme.typography.bodySmall)
    }
    Text("已启用 "+installed.count { it.enabled }+" / "+installed.size+"   ·   QuickJS-ng",color=colors.onSurfaceVariant)
    installed.forEach { pkg ->
        key(pkg.id) {
            GlassPanel {
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp).toggleable(pkg.enabled,enabled=!busy,role=Role.Switch) { enabled ->
                    update {
                        store.save(PluginPackage(pkg.json.put("enabled",enabled)))
                        ""
                    }
                },verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end=8.dp)) {
                        Text(pkg.title,fontWeight=FontWeight.SemiBold)
                        Text(listOf(pkg.version,pkg.manifest.str("author")).filter(String::isNotBlank).joinToString(" · "),
                            style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                    }
                    GlassSwitch(pkg.enabled,null,enabled=!busy)
                }
                Text(pkg.capabilities.mapNotNull { names[it] }.joinToString(" · "),color=colors.primary)
                Text(pkg.id,style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                    if (pkg.fields.isNotEmpty()) TextButton({ settings=pkg },enabled=!busy) { Text("配置") }
                    TextButton({ remove=pkg },enabled=!busy) { Text("移除",color=colors.error) }
                }
            }
        }
    }
    if (pending.isNotEmpty()) {
        val items = pending
        CiyuDialog(onDismissRequest={ pending=emptyList() },title={ Text("导入 "+items.size+" 个插件？") },
            text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("将离线检查脚本，导入后默认关闭。同 ID 插件会被替换并清除原配置。")
                items.forEach { p ->
                    val prefix = if (installed.any { it.id == p.id }) "替换 · " else ""
                    Text(prefix+p.title+"  "+p.version+"\n"+p.id,style=MaterialTheme.typography.bodyMedium)
                }
            } },
            dismissButton={ TextButton({ pending=emptyList() }) { Text("取消") } },
            confirmButton={ TextButton(enabled=!busy,onClick={
                pending=emptyList()
                update {
                    val errors = mutableListOf<String>()
                    for (pkg in items) try {
                        pkg.validate(context)
                        store.save(pkg)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        errors += pkg.title+" · "+issue(e)
                    }
                    "已导入 "+(items.size-errors.size)+" 个，请按需启用"+errors.joinToString("\n",prefix=if(errors.isEmpty()) "" else "\n")
                }
            }) { Text("检查并导入") } })
    }
    remove?.let { pkg ->
        CiyuDialog(onDismissRequest={ remove=null },title={ Text("移除"+pkg.title+"？") },
            text={ Text("同时删除本机保存的插件配置。") },
            confirmButton={ TextButton({ remove=null; update { store.remove(pkg); "已移除" } }) { Text("移除") } },
            dismissButton={ TextButton({ remove=null }) { Text("取消") } })
    }
    settings?.let { pkg ->
        val values = remember(pkg) { mutableStateMapOf<String,String>().apply {
            pkg.fields.forEach { field -> val k=field.str("key"); put(k,pkg.config.optString(k)) }
        } }
        CiyuDialog(onDismissRequest={ settings=null }, title={ Text(pkg.title) },
            text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("配置仅交给此插件，保存在应用私有目录。插件可将填写的内容发往网络。",style=MaterialTheme.typography.bodySmall)
                pkg.fields.forEach { f ->
                    val k=f.str("key")
                    val label=pkg.local(f.str("title").ifBlank { k })
                    val value=values[k].orEmpty()
                    when(f.str("type")) {
                        "switch" -> Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Text(label,Modifier.weight(1f)); GlassSwitch(value.toBoolean(),{ values[k]=it.toString() })
                        }
                        "dropdown" -> {
                            Text(label,style=MaterialTheme.typography.labelLarge)
                            f.rows("options").forEach { option ->
                                val v=option.str("value")
                                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable { values[k]=v },
                                    verticalAlignment=Alignment.CenterVertically) {
                                    RadioButton(value==v,null)
                                    Text(pkg.local(option.str("label").ifBlank { v }),Modifier.padding(start=10.dp))
                                }
                            }
                        }
                        else -> OutlinedTextField(value,{ values[k]=it.take(8192) },label={ Text(label) },
                            singleLine=true,visualTransformation=if(f.str("type")=="password") PasswordVisualTransformation() else VisualTransformation.None)
                    }
                }
            } },confirmButton={ TextButton({
                settings=null
                val config = JSONObject(values.toMap())
                update { store.save(PluginPackage(pkg.json.put("config",config))); "配置已保存" }
            }) { Text("保存") } },dismissButton={ TextButton({ settings=null }) { Text("取消") } })
    }
}

private val names = mapOf("searchSongs" to "标签","getLyrics" to "歌词","searchCovers" to "封面")

