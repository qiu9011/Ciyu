package io.github.qiu9011.ciyu

import android.content.Context
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CancellationException

object Diagnostics {
    val log=MutableStateFlow<List<String>>(emptyList())
    private var prefs:android.content.SharedPreferences?=null
    fun initialize(context: Context) {
        if(prefs!=null) return
        prefs=context.getSharedPreferences("diagnostic",0)
        log.value=prefs?.getString("errors",null)?.split("\n—\n").orEmpty()
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { report("未捕获异常",e); prefs?.edit()?.putString("errors",log.value.joinToString("\n—\n"))?.commit() }
            previous?.uncaughtException(t,e)
        }
    }
    @Synchronized fun report(stage:String,error:Throwable) {
        if(error is CancellationException)return
        val now=SimpleDateFormat("MM-dd HH:mm:ss",Locale.ROOT).format(Date())
        val entry=now+"  "+stage.take(42)+"\n"+generateSequence(error){it.cause}.take(4).joinToString("\n") { e ->
            e.javaClass.simpleName+"\n"+e.stackTrace.take(8).joinToString("\n") { it.className.substringAfterLast('.')+"."+it.methodName+"  "+it.lineNumber }
        }
        log.value=(listOf(entry)+log.value).take(80)
        prefs?.edit()?.putString("errors",log.value.joinToString("\n—\n"))?.apply()
    }
    fun clear(){ log.value=emptyList();prefs?.edit()?.clear()?.apply() }
}
fun Throwable.notice()=when(this){
    is SecurityException -> "没有写入权限，请授权或另存"
    is IllegalArgumentException,is IllegalStateException -> message?.take(130)?:"不支持此操作"
    is java.io.FileNotFoundException -> "文件不可用，请检查路径和权限"
    else -> "处理失败（"+javaClass.simpleName+"），可在开发者模式查看"
}
