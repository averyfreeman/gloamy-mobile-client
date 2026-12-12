package com.owly.mobile

import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal val wire = Json { ignoreUnknownKeys = true }

@Serializable
internal class SavedSession(val origin: String, val token: String, val expiresAt: String) {
    fun expired(now: Instant = Instant.now()): Boolean =
        runCatching { !Instant.parse(expiresAt).isAfter(now) }.getOrDefault(true)
}

@Serializable
internal data class LoginRequest(val client: String, @SerialName("ttl_secs") val ttlSeconds: Int)

@Serializable
internal class LoginResponse(
    val paired: Boolean,
    val token: String,
    @SerialName("expires_at") val expiresAt: String,
)

@Serializable
internal data class SessionResponse(val authenticated: Boolean)

@Serializable
internal data class ChatRequest(val message: String, @SerialName("session_id") val sessionId: String? = null)

@Serializable
internal data class ChatResponse(
    val response: String,
    val model: String,
    @SerialName("thread_id") val threadId: String,
)

@Serializable
internal data class HistoryResponse(val history: List<HistoryItem>)

@Serializable
internal data class HistoryItem(
    val id: String,
    val title: String,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("message_count") val messageCount: Int,
)

@Serializable
internal data class ThreadResponse(@SerialName("thread_id") val threadId: String, val messages: List<Message>)

@Serializable
internal data class Message(val role: String, val content: String)

@Serializable
internal data class SocketMessage(val type: String, val content: String)

@Serializable
internal data class SocketEvent(
    val type: String,
    val content: String? = null,
    val name: String? = null,
    val args: JsonObject? = null,
    val output: String? = null,
    @SerialName("full_response") val fullResponse: String? = null,
    val message: String? = null,
)

internal class GatewayFailure(val code: Int, val retryAfterSeconds: Long? = null) : IOException()
internal class CompatibilityFailure : IOException()
internal class InterruptedTurn : IOException()
internal class SocketUnavailable : IOException()

internal data class GatewayProfile(val local: Boolean, val operations: Set<Pair<String, String>>) {
    fun has(method: String, path: String) = (method.lowercase() to path) in operations

    companion object {
        fun parse(body: String): GatewayProfile {
            try {
                val document = wire.parseToJsonElement(body).jsonObject
                val format = document.getValue("openapi").jsonPrimitive.content
                val version = document.getValue("info").jsonObject.getValue("version").jsonPrimitive.content
                if (!Regex("""3\.1\.[0-9]+""").matches(format) ||
                    !Regex("""0\.6\.[0-9]+""").matches(version)
                ) throw CompatibilityFailure()
                val paths = document.getValue("paths").jsonObject
                val operations = paths.flatMap { (path, entry) ->
                    entry.jsonObject.filter { (key, value) ->
                        key in setOf("get", "post", "put", "delete", "patch") && value is JsonObject
                    }.keys.map { it to path }
                }.toSet()
                val profile = GatewayProfile(("get" to "/ws/chat") in operations, operations)
                if (!profile.has("post", "/api/auth/login") ||
                    !profile.has("get", "/api/auth/session") ||
                    !profile.has("post", "/api/auth/logout") ||
                    !profile.has("post", "/api/chat")
                ) throw CompatibilityFailure()
                return profile
            } catch (_: IllegalArgumentException) {
                throw CompatibilityFailure()
            } catch (_: NoSuchElementException) {
                throw CompatibilityFailure()
            }
        }
    }
}

internal fun gatewayOrigin(input: String, debug: Boolean): HttpUrl {
    val url = input.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException()
    require(url.username.isEmpty() && url.password.isEmpty() &&
        url.encodedPath == "/" && url.query == null && url.fragment == null)
    require(url.isHttps || debug && url.host in setOf("127.0.0.1", "10.0.2.2"))
    return url
}

internal class Gateway(private val origin: HttpUrl, private val client: OkHttpClient = gatewayClient) {
    val isSecure get() = origin.isHttps

    private fun request(path: String, method: String, token: String?, body: String?): Request.Builder {
        val url = origin.newBuilder()
        path.trimStart('/').split('/').forEach { url.addEncodedPathSegment(it) }
        val requestBody = body?.toRequestBody("application/json".toMediaType())
            ?: if (method in setOf("POST", "PUT")) ByteArray(0).toRequestBody(null) else null
        return Request.Builder().url(url.build()).method(method, requestBody?.let(::OneShotBody))
            .apply { if (token != null) header("Authorization", "Bearer $token") }
    }

    suspend fun raw(method: String, path: String, token: String? = null, body: String? = null): String =
        call(request(path, method, token, body).build())

    suspend inline fun <reified T> decode(
        method: String, path: String, token: String? = null, body: String? = null,
    ): T = wire.decodeFromString(raw(method, path, token, body))

    suspend fun profile() = GatewayProfile.parse(raw("GET", "/api/openapi.json"))

    suspend fun health() {
        raw("GET", "/health")
    }

    suspend fun login(code: String): SavedSession {
        val input = wire.encodeToString(LoginRequest("mobile-android", 2_592_000))
        val response = wire.decodeFromString<LoginResponse>(
            call(request("/api/auth/login", "POST", null, input).header("X-Pairing-Code", code).build()),
        )
        val saved = SavedSession(origin.toString(), response.token, response.expiresAt)
        if (!response.paired || saved.token.isBlank() || saved.expired()) throw IOException()
        return saved
    }

    suspend fun validate(token: String) = decode<SessionResponse>("GET", "/api/auth/session", token).authenticated

    suspend fun chat(token: String, content: String, thread: String?) = decode<ChatResponse>(
        "POST", "/api/chat", token, wire.encodeToString(ChatRequest(content, thread)),
    )

    fun socketTurn(token: String, content: String): Flow<SocketEvent> = callbackFlow {
        val request = request("/ws/chat", "GET", token, null).build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!webSocket.send(wire.encodeToString(SocketMessage("message", content)))) {
                    close(InterruptedTurn())
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = try {
                    wire.decodeFromString<SocketEvent>(text)
                } catch (_: IllegalArgumentException) {
                    close(InterruptedTurn())
                    return
                }
                if (trySendBlocking(event).isFailure) {
                    close(InterruptedTurn())
                    return
                }
                if (event.type == "done" || event.type == "error") close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close(InterruptedTurn())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val error = when (response?.code) {
                    404, 405, 426 -> SocketUnavailable()
                    null -> InterruptedTurn()
                    else -> GatewayFailure(response.code)
                }
                close(error)
                response?.body?.close()
            }
        })
        awaitClose {
            if (!socket.close(1000, null)) socket.cancel()
        }
    }

    private suspend fun call(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val body = it.body?.string().orEmpty()
                        if (!it.isSuccessful) {
                            val retryAfter = it.header("Retry-After")?.toLongOrNull()
                                ?: runCatching {
                                    wire.parseToJsonElement(body).jsonObject["retry_after"]?.jsonPrimitive?.content
                                        ?.toLongOrNull()
                                }.getOrNull()
                            throw GatewayFailure(it.code, retryAfter)
                        }
                        continuation.resume(body)
                    }
                } catch (e: IOException) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }
}

internal fun pathSegment(value: String): String {
    require(value.isNotEmpty() && value != "." && value != "..")
    return HttpUrl.Builder().scheme("https").host("invalid.example")
        .addPathSegment(value).build().encodedPath.removePrefix("/")
}

private class OneShotBody(private val body: RequestBody) : RequestBody() {
    override fun contentType() = body.contentType()
    override fun contentLength() = body.contentLength()
    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    override fun isOneShot() = true
}

private val gatewayClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(310, TimeUnit.SECONDS)
    .callTimeout(320, TimeUnit.SECONDS)
    .pingInterval(20, TimeUnit.SECONDS)
    .build()
