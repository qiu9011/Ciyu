package io.github.qiu9011.ciyu.search

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal object SpotifyLogin {
    const val redirectUri = "http://127.0.0.1:43781/callback"
    private const val port = 43781
    private const val loginTimeout = 180_000L

    private data class Session(
        val clientId: String,
        val token: String,
        val refresh: String,
        val expiresAt: Long
    )

    private var session by mutableStateOf<Session?>(null)
    private val lock = Mutex()
    private val random = SecureRandom()
    val connected: Boolean get() = session != null
    private val tokenClient by lazy {
        OkHttpClient.Builder()
            .dns(CatalogDns)
            .callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun logout() {
        session = null
    }

    private fun encode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun randomString(): String = encode(ByteArray(32).also(random::nextBytes))

    suspend fun login(context: Context, clientId: String) {
        require(clientId.matches(Regex("[0-9a-fA-F]{32}")))
        lock.withLock {
            val verifier = randomString() + randomString()
            val challenge = encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
            val state = randomString()
            val code = withContext(Dispatchers.IO) {
                ServerSocket().use { server ->
                    server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                    server.soTimeout = 500
                    val address = url(
                        "https://accounts.spotify.com/authorize",
                        "client_id" to clientId, "response_type" to "code",
                        "redirect_uri" to redirectUri, "state" to state,
                        "code_challenge_method" to "S256", "code_challenge" to challenge
                    )
                    withContext(Dispatchers.Main) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
                    }
                    withTimeout(loginTimeout) { callback(server, state) }
                }
            }
            val body = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("client_id", clientId)
                .add("code", code)
                .add("redirect_uri", redirectUri)
                .add("code_verifier", verifier)
                .build()
            session = exchange(clientId, body)
        }
    }

    private suspend fun callback(server: ServerSocket, state: String): String {
        while (true) {
            currentCoroutineContext().ensureActive()
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            socket.use {
                socket.soTimeout = 1000
                try {
                    val input = socket.getInputStream()
                    val line = StringBuilder()
                    while (line.length < 8192) {
                        val byte = input.read()
                        if (byte == -1 || byte == 10) break
                        if (byte != 13) line.append(byte.toChar())
                    }
                    if (line.length >= 8192) return@use
                    var headerSize = 0
                    var previous = 10
                    while (headerSize < 32768) {
                        currentCoroutineContext().ensureActive()
                        val b = input.read()
                        if (b == -1 || (b == 10 && previous == 10)) break
                        if (b != 13) previous = b
                        headerSize++
                    }
                    if (headerSize >= 32768) return@use
                    val request = line.toString().split(' ')
                    val uri = request.getOrNull(1)?.let(Uri::parse)
                    val valid = request.firstOrNull() == "GET" && uri?.path == "/callback" &&
                        uri?.isRelative == true && MessageDigest.isEqual(
                            (uri?.getQueryParameter("state") ?: "").toByteArray(), state.toByteArray()
                        )
                    val code = if (valid) uri?.getQueryParameter("code") else null
                    val granted = !code.isNullOrBlank()
                    val message = when {
                        granted -> "Authorization received. Return to the app."
                        valid -> "Authorization declined. Return to the app."
                        else -> "Invalid authorization response."
                    }
                    val body = "<html><meta charset=utf-8><title>Spotify</title><body>$message</body></html>"
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val status = if (valid) "200 OK" else "400 Bad Request"
                    socket.getOutputStream().apply {
                        write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\n" +
                            "Referrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                        write(bytes)
                        flush()
                    }
                    if (granted) return code!!
                    if (valid) throw RemoteIssue("Spotify 授权被拒绝")
                } catch (_: SocketTimeoutException) {
                    // Ignore incomplete requests while waiting for the real redirect.
                }
            }
        }
    }

    private suspend fun exchange(clientId: String, body: FormBody, refresh: String = ""): Session =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("https://accounts.spotify.com/api/token").post(body).build()
            CatalogDns.transport(tokenClient).newBuilder().followRedirects(false).followSslRedirects(false).build()
                .newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw RemoteIssue("Spotify 授权失败（HTTP ${response.code}）")
                val result = JSONObject(response.peekBody(65536).string())
                val token = result.optString("access_token")
                val seconds = result.optLong("expires_in")
                if (token.isBlank() || seconds <= 0L) throw RemoteIssue("Spotify 授权响应无效")
                Session(
                    clientId, token, result.optString("refresh_token").ifBlank { refresh },
                    SystemClock.elapsedRealtime() + seconds.coerceAtMost(86400L) * 1000L
                )
            }
        }

    suspend fun accessToken(): String? {
        if (session == null) return null
        return lock.withLock {
            val current = session ?: return@withLock null
            if (SystemClock.elapsedRealtime() + 60_000 < current.expiresAt) return@withLock current.token
            if (current.refresh.isBlank()) {
                session = null
                return@withLock null
            }
            try {
                val body = FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", current.refresh)
                    .add("client_id", current.clientId)
                    .build()
                val refreshed = exchange(current.clientId, body, current.refresh)
                if (session !== current) return@withLock null
                session = refreshed
                refreshed.token
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (session === current && SystemClock.elapsedRealtime() < current.expiresAt) current.token
                else {
                    if (session === current) session = null
                    null
                }
            }
        }
    }
}

@Composable
internal fun SpotifyLoginSettings() {
    val context = LocalContext.current
    val handler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { context.getSharedPreferences("providers", Context.MODE_PRIVATE) }
    var expanded by remember { mutableStateOf(false) }
    var clientId by remember { mutableStateOf(prefs.getString("spotifyClientId", "").orEmpty()) }
    var message by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        TextButton(onClick = { expanded = !expanded }) {
            Text("Spotify 官方授权 · ${if (SpotifyLogin.connected) "已授权" else "可选"} ${if (expanded) "▴" else "▾"}")
        }
        if (expanded) {
            Text("在 Spotify Developer Dashboard 中创建自己的应用，添加下方的 Redirect URI。仅用于曲目信息搜索，无需额外账号读取权限。授权在本次进程内有效。", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { runCatching { handler.openUri("https://developer.spotify.com/dashboard") } }) {
                Text("打开开发者控制台 ↗")
            }
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(SpotifyLogin.redirectUri, style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedTextField(
                value = clientId, onValueChange = { clientId = it.trim() },
                label = { Text("Client ID") }, singleLine = true,
                enabled = job == null && !SpotifyLogin.connected,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (job != null) {
                            job?.cancel()
                            message = "已取消授权"
                        } else if (SpotifyLogin.connected) {
                            SpotifyLogin.logout()
                            message = "已清除本地授权"
                        } else {
                            prefs.edit().putString("spotifyClientId", clientId).apply()
                            job = scope.launch {
                                try {
                                    message = "请在浏览器中完成授权（3 分钟内）"
                                    SpotifyLogin.login(context, clientId)
                                    message = "授权成功"
                                } catch (_: TimeoutCancellationException) {
                                    message = "授权超时，请重试"
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    message = if (e is RemoteIssue) e.reason else "Spotify 授权未完成，请检查网络、Client ID 和回调地址"
                                } finally {
                                    job = null
                                }
                            }
                        }
                    },
                    enabled = job != null || SpotifyLogin.connected || clientId.matches(Regex("[0-9a-fA-F]{32}"))
                ) {
                    Text(when {
                        job != null -> "取消"
                        SpotifyLogin.connected -> "退出授权"
                        else -> "打开浏览器授权"
                    })
                }
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}


