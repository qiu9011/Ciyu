package io.github.qiu9011.ciyu

import android.app.Instrumentation
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.*
import android.os.Bundle
import android.os.SystemClock.elapsedRealtime
import io.github.qiu9011.ciyu.search.*
import kotlinx.coroutines.*

/** Public sample only. Uses the production network selector. */
fun Instrumentation.catalogCheck(options: Bundle) {
    CatalogDns.init(targetContext)
    CatalogDns.enabled=options.getString("dns")=="true"
    val cm = targetContext.getSystemService(ConnectivityManager::class.java)
    val report=Bundle()
    val wifi = options.getString("wifi")=="true"
    CatalogDns.wifiOnly=wifi
    val network=if(wifi) CatalogDns.wifiNetwork() else cm.activeNetwork
    val cap=cm.getNetworkCapabilities(network)
    val isVpn=cap?.hasTransport(TRANSPORT_VPN)
    report.putString("network","boundWifi=$wifi wifi=${cap?.hasTransport(TRANSPORT_WIFI)} vpn=$isVpn")
    val providers=options.getString("only")?.split(",")
    val sample=when(options.getString("cn")) {"true" -> "周杰伦 晴天"; "kw" -> "张杰 逆战"; "mix" -> null;else -> "Adele Hello"}
    report.putString("sample",sample?:"AMLL=周杰伦 晴天,Spotify=Jay Chou 晴天,KW=逆战,others=Hello")
    val assets=options.getString("assets")!="false"
    val variants=options.getString("variant","auto").split(",")
    val targets=Provider.entries.filter{providers==null||it.name in providers}
    val gate=kotlinx.coroutines.sync.Semaphore(4)
    fun failure(e:Throwable)=issue(e).replace(" ","_")+"."+e.javaClass.simpleName
    try {
        runBlocking(Dispatchers.IO) {
            targets.map{p->async{
                val query=sample?:p.testQuery
                gate.acquire()
                try {
                    for(v in variants){
                        val start=elapsedRealtime()
                        val result=runCatching {
                            val hits=withTimeoutOrNull(if(v=="auto") p.routeTimeout*2+500 else p.routeTimeout){if(v=="auto")catalog(p,query) else searchRoute(p,query,v=="backup")}?:throw RemoteIssue("超时")
                            val ms=elapsedRealtime()-start
                            val best=hits.firstOrNull { it.matchesSample(query) }
                            val song=best?:hits.firstOrNull()
                            val words=async{
                                if(assets && song?.canProvideLyrics==true)runCatching{
                                    withTimeoutOrNull(15000L){ lyrics(song).original.length.toString() }?:"timeout"
                                }.getOrElse{failure(it)} else "-"
                            }
                            val img=if(assets && song?.canProvideCover==true)runCatching{
                                withTimeoutOrNull(13000L){picture(song).size.toString()}?:"timeout"
                            }.getOrElse{failure(it)} else "-"
                            "count=${hits.size} exact=${best!=null} backup=${song?.backup} ms=$ms words=${words.await()} image=$img"
                        }.getOrElse{failure(it)+" ms="+(elapsedRealtime()-start)}
                        synchronized(report){report.putString(p.name+"_"+v,result)}
                    }
                }finally{gate.release()}
            }}.awaitAll()
        }
    }finally{ CatalogDns.wifiOnly=false }
    report.putInt("dnsRecovered",CatalogDns.recoveries.get())
    finish(-1,report)
}
