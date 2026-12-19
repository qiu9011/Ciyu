package io.github.qiu9011.ciyu.search

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import java.net.Proxy
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Use the system first. The independent HTTPS client resolves only its own
// bootstrap hosts, keeps hostname validation, and never receives song queries.
internal object CatalogDns : Dns {
    @Volatile private var connectivity: ConnectivityManager? = null
    @Volatile var enabled = false
    @Volatile var wifiOnly = false
    private val wifiClients = mutableMapOf<OkHttpClient,Pair<Network,OkHttpClient>>()
    val recoveries = AtomicInteger()
    @Synchronized fun init(context: Context) {
        if(connectivity!=null) return
        connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        enabled = context.getSharedPreferences("providers",0).getBoolean("dnsFallback",false)
        wifiOnly = context.getSharedPreferences("providers",0).getBoolean("wifiOnly",false)
    }
    @Suppress("DEPRECATION")
    fun wifiNetwork():Network? {
        val cm=connectivity?:return null
        return cm.allNetworks.firstOrNull { net ->
            val c=cm.getNetworkCapabilities(net)
            c!=null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    // Scope to catalog requests. Never bind the process or change system settings.
    fun transport(normal:OkHttpClient):OkHttpClient {
        if(!wifiOnly) return normal
        val wifi=wifiNetwork()?:throw RemoteIssue("Wi-Fi 不可用，请连接 Wi-Fi 或关闭直连",true)
        return synchronized(this) {
            wifiClients[normal]?.takeIf { it.first==wifi }?.second ?: normal.newBuilder()
                .proxy(Proxy.NO_PROXY).socketFactory(wifi.socketFactory)
                .connectionPool(okhttp3.ConnectionPool())
                .dns { host -> lookupFor(host,wifi) }
                .build().also { wifiClients[normal]=wifi to it }
        }
    }
    private val servers = mapOf("dns.alidns.com" to "223.5.5.5", "cloudflare-dns.com" to "1.1.1.1")
    private val bootstrap by lazy {
        OkHttpClient.Builder().dns { host ->
            val ip = servers[host] ?: throw UnknownHostException()
            listOf(InetAddress.getByName(ip))
        }.followRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(1700, TimeUnit.MILLISECONDS).build()
    }
    override fun lookup(hostname: String) = lookupFor(hostname,null)
    private fun lookupFor(hostname:String, wifi:Network?):List<InetAddress>{
        val addresses = try { wifi?.getAllByName(hostname)?.toList() ?: Dns.SYSTEM.lookup(hostname) } catch (e: UnknownHostException) {
            if (!enabled || '.' !in hostname || hostname.endsWith(".local") || hostname.endsWith(".internal")) throw e
            val cm = connectivity ?: throw e
            val network = cm.activeNetwork ?: throw e
            if(wifi!=null && wifi!=network) throw e
            if (cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != false ||
                cm.getLinkProperties(network)?.isPrivateDnsActive != false) throw e
            resolve(hostname).ifEmpty { throw e }.also { recoveries.incrementAndGet() }
        }
        return addresses.filter(::publicAddress).ifEmpty { throw UnknownHostException() }
    }

    private data class Resolution(val expires:Long,val ips:List<InetAddress>)
    private val recent=android.util.LruCache<Pair<Network,String>,Resolution>(48)
    private fun resolve(host: String): List<InetAddress> {
        val key=(connectivity?.activeNetwork ?: return emptyList()) to host
        val now=android.os.SystemClock.elapsedRealtime()
        recent.get(key)?.takeIf { it.expires>now }?.let {return it.ips}
        var ttl=45L
        for (endpoint in listOf("https://dns.alidns.com/resolve","https://cloudflare-dns.com/dns-query")) {
            val records = try {
                val req = Request.Builder().url(url(endpoint,"name" to host,"type" to "A"))
                    .header("Accept","application/dns-json").build()
                bootstrap.newCall(req).execute().use {
                    if (!it.isSuccessful) emptyList() else {
                        val data = JSONObject(it.peekBody(65536).string())
                        if(data.optInt("Status",-1)!=0) emptyList() else
                            data.rows("Answer").onEach { ttl=minOf(ttl,it.optLong("TTL",0)) }.filter { row -> row.optInt("type")==1 }
                                .mapNotNull { row -> parseV4(row.str("data")) }.filter(::publicAddress)
                    }
                }
            } catch (_: Exception) { emptyList() }
            if (records.isNotEmpty()) return records.distinct().also {
                if(ttl>0) recent.put(key,Resolution(now+ttl*1000,it))
            }
        }
        return emptyList()
    }
}

internal fun parseV4(text:String): InetAddress? {
    val parts=text.split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4) { i ->
        val n=parts[i].toIntOrNull() ?: return null
        if(n !in 0..255 || n.toString()!=parts[i]) return null
        n.toByte()
    }
    return InetAddress.getByAddress(bytes)
}

internal fun publicAddress(ip:InetAddress):Boolean {
    if(ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress ||
        ip.isAnyLocalAddress || ip.isMulticastAddress) return false
    val b=ip.address
    if(b.size==16) return b[0].toInt() and 0xfe != 0xfc
    val first=b[0].toInt() and 255
    return first in 1..223 && !(first==100 && (b[1].toInt() and 255) in 64..127)
}
