package com.owly.mobile

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal data class ToolActivity(val name: String, val output: String? = null)

internal data class ChatTurn(
    val text: String = "",
    val tools: List<ToolActivity> = emptyList(),
    val complete: Boolean = false,
) {
    fun accept(event: SocketEvent): ChatTurn = when (event.type) {
        "chunk" -> copy(text = text + (event.content ?: throw InterruptedTurn()))
        "tool_call" -> copy(tools = tools + ToolActivity(event.name ?: throw InterruptedTurn()))
        "tool_result" -> {
            val index = tools.indexOfFirst { it.name == event.name && it.output == null }
            if (index < 0) throw InterruptedTurn()
            copy(tools = tools.mapIndexed { i, tool ->
                if (i == index) tool.copy(output = event.output ?: throw InterruptedTurn()) else tool
            })
        }
        "done" -> copy(text = event.fullResponse ?: text, complete = true)
        "error" -> throw ChatRejected()
        else -> this
    }
}

private class ChatRejected : IOException()

internal data class ChatEntry(val role: String, val text: String, val tools: List<ToolActivity> = emptyList())

internal data class OwlyState(
    val origin: String = "",
    val starting: Boolean = true,
    val connectionBusy: Boolean = false,
    val profile: GatewayProfile? = null,
    val sessionActive: Boolean = false,
    val connectionError: String? = null,
    val entries: List<ChatEntry> = emptyList(),
    val threadId: String? = null,
    val chatBusy: Boolean = false,
    val chatError: String? = null,
    val history: List<HistoryItem> = emptyList(),
    val historyBusy: Boolean = false,
    val historyError: String? = null,
)

internal class OwlyViewModel(application: Application) : AndroidViewModel(application) {
    private val store: SessionStore = KeystoreSessionStore(application)
    private val mutable = MutableStateFlow(OwlyState())
    val state = mutable.asStateFlow()
    private var session: SavedSession? = null
    private var connection: Job? = null
    private var turn: Job? = null
    private var historyJob: Job? = null
    private var initialized = false

    fun foreground() {
        if (connection?.isActive == true) return
        refresh()
    }

    fun refresh() = connectJob {
        if (!initialized) {
            initialized = true
            session = try {
                withContext(Dispatchers.IO) { store.read() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message("The saved session is unavailable. Pair again to replace it.")
                null
            }
        }
        val saved = session ?: return@connectJob
        mutable.update { it.copy(origin = saved.origin) }
        if (saved.expired()) {
            if (forget()) message("Your session expired. Pair again.")
            return@connectJob
        }
        val gateway = gateway(saved.origin)
        val profile = gateway.profile()
        val valid = try {
            gateway.validate(saved.token)
        } catch (e: GatewayFailure) {
            if (e.code != 401) throw e
            false
        }
        if (!valid) {
            invalidate(saved)
            return@connectJob
        }
        if (session === saved) {
            mutable.update { it.copy(profile = profile, sessionActive = true, connectionError = null) }
        }
    }

    fun pair(origin: String, code: String) = connectJob {
        val url = gatewayOrigin(origin, BuildConfig.DEBUG)
        val gateway = Gateway(url)
        val profile = gateway.profile()
        val cleanedCode = code.trim()
        if (cleanedCode.isEmpty() || (profile.local && !Regex("[0-9]{6}").matches(cleanedCode))) {
            message(if (profile.local) "Enter the six-digit gateway pairing code." else "Enter the gateway invitation.")
            return@connectJob
        }
        if (profile.has("get", "/health")) gateway.health()
        val replacement = gateway.login(cleanedCode)
        withContext(Dispatchers.IO) { store.save(replacement) }
        session = replacement
        mutable.value = OwlyState(
            origin = replacement.origin, starting = false, profile = profile, sessionActive = true,
        )
    }

    fun signOut() = connectJob {
        val saved = session ?: return@connectJob
        turn?.cancel()
        historyJob?.cancel()
        var revoked = false
        try {
            withTimeout(4_000) { gateway(saved.origin).raw("POST", "/api/auth/logout", saved.token) }
            revoked = true
        } catch (e: GatewayFailure) {
            revoked = e.code == 401
        } catch (_: TimeoutCancellationException) {
            // Completing local sign-out does not depend on the gateway being reachable.
        } catch (_: IOException) {
        }
        if (forget() && !revoked) message("Signed out here. The gateway could not confirm revocation.")
    }

    fun newChat() {
        if (state.value.chatBusy) return
        historyJob?.cancel()
        mutable.update { it.copy(entries = emptyList(), threadId = null, chatError = null, historyBusy = false) }
    }

    fun send(prompt: String) {
        val content = prompt.trim()
        val snapshot = state.value
        val saved = session ?: return
        val profile = snapshot.profile ?: return
        if (content.isBlank() || snapshot.chatBusy || !snapshot.sessionActive) return
        if (content.encodeToByteArray().size > 32_768) {
            mutable.update { it.copy(chatError = "The message exceeds 32 KB.") }
            return
        }
        mutable.update {
            it.copy(entries = it.entries + ChatEntry("user", content), chatBusy = true, chatError = null)
        }
        turn = viewModelScope.launch {
            val gateway = gateway(saved.origin)
            var response = ChatTurn()
            try {
                if (profile.local && snapshot.threadId == null) {
                    try {
                        withTimeout(310_000) {
                            gateway.socketTurn(saved.token, content).collect { event ->
                                response = response.accept(event)
                                if (session === saved) showReply(response)
                            }
                        }
                        if (!response.complete) throw InterruptedTurn()
                    } catch (_: SocketUnavailable) {
                        sendHttp(gateway, saved, content, snapshot.threadId)
                    }
                } else {
                    sendHttp(gateway, saved, content, snapshot.threadId)
                }
            } catch (_: TimeoutCancellationException) {
                interrupted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatewayFailure) {
                if (e.code == 401) invalidate(saved)
                else mutable.update { it.copy(chatError = errorText(e)) }
            } catch (_: ChatRejected) {
                mutable.update { it.copy(chatError = "The gateway could not answer this message.") }
            } catch (_: Exception) {
                interrupted()
            } finally {
                mutable.update { it.copy(chatBusy = false) }
            }
        }
    }

    fun loadHistory() {
        val snapshot = state.value
        if (snapshot.profile?.has("get", "/api/history") != true) return
        historyRequest { gateway, saved ->
            val result = gateway.decode<HistoryResponse>("GET", "/api/history", saved.token)
            if (session !== saved) return@historyRequest
            mutable.update { it.copy(history = result.history) }
        }
    }

    fun openThread(id: String, onOpened: () -> Unit) {
        val snapshot = state.value
        if (snapshot.chatBusy || snapshot.profile?.has("get", "/api/session/{thread_id}") != true) return
        historyRequest { gateway, saved ->
            val result = gateway.decode<ThreadResponse>("GET", "/api/session/${pathSegment(id)}", saved.token)
            if (session !== saved) return@historyRequest
            mutable.update {
                it.copy(threadId = result.threadId, entries = result.messages.map { message ->
                    ChatEntry(message.role, message.content)
                }, chatError = null)
            }
            onOpened()
        }
    }

    fun access(): GatewayAccess? {
        val saved = session ?: return null
        val profile = state.value.profile ?: return null
        if (!state.value.sessionActive) return null
        return GatewayAccess(gateway(saved.origin), saved.token, profile) { invalidate(saved) }
    }

    private suspend fun sendHttp(gateway: Gateway, saved: SavedSession, content: String, threadId: String?) {
        val reply = gateway.chat(saved.token, content, threadId)
        if (session === saved) {
            showReply(ChatTurn(reply.response, complete = true))
            mutable.update { it.copy(threadId = reply.threadId) }
        }
    }

    private fun showReply(response: ChatTurn) {
        val entry = ChatEntry("assistant", response.text, response.tools)
        mutable.update {
            val entries = if (it.entries.lastOrNull()?.role == "assistant") it.entries.dropLast(1)
                else it.entries
            it.copy(entries = entries + entry)
        }
    }

    private fun interrupted() {
        mutable.update {
            it.copy(chatError = "The reply was interrupted. Check history before sending again.")
        }
    }

    private fun historyRequest(block: suspend (Gateway, SavedSession) -> Unit) {
        val saved = session ?: return
        if (!state.value.sessionActive) return
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            mutable.update { it.copy(historyBusy = true, historyError = null) }
            try {
                block(gateway(saved.origin), saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is GatewayFailure && e.code == 401) invalidate(saved)
                else mutable.update { it.copy(historyError = errorText(e)) }
            } finally {
                mutable.update { it.copy(historyBusy = false) }
            }
        }
    }

    private fun connectJob(action: suspend () -> Unit) {
        if (connection?.isActive == true) return
        connection = viewModelScope.launch {
            mutable.update { it.copy(connectionBusy = true, connectionError = null) }
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: CompatibilityFailure) {
                mutable.update { it.copy(sessionActive = false, profile = null) }
                message(errorText(e))
            } catch (e: GatewayFailure) {
                mutable.update { it.copy(sessionActive = false) }
                message(errorText(e))
            } catch (_: IllegalArgumentException) {
                message("Enter an HTTPS gateway address without a path.")
            } catch (e: Exception) {
                mutable.update { it.copy(sessionActive = false) }
                message(errorText(e))
            } finally {
                mutable.update { it.copy(starting = false, connectionBusy = false) }
            }
        }
    }

    private suspend fun invalidate(saved: SavedSession) {
        if (session !== saved) return
        if (forget()) message("Your session ended. Pair again.")
    }

    private suspend fun forget(): Boolean {
        session = null
        val origin = state.value.origin
        mutable.value = OwlyState(origin = origin, starting = false, connectionBusy = state.value.connectionBusy)
        try {
            withContext(Dispatchers.IO) { store.clear() }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("Could not finish removing the saved session. Clear Owly’s app data before reconnecting.")
            return false
        }
    }

    private fun message(text: String) = mutable.update { it.copy(connectionError = text) }

    private fun gateway(origin: String) = Gateway(gatewayOrigin(origin, BuildConfig.DEBUG))
}

internal class GatewayAccess(
    val gateway: Gateway,
    val token: String,
    val profile: GatewayProfile,
    private val unauthorized: suspend () -> Unit,
) {
    suspend fun raw(method: String, path: String, body: String? = null): String {
        try {
            return gateway.raw(method, path, token, body)
        } catch (e: GatewayFailure) {
            if (e.code == 401) unauthorized()
            throw e
        }
    }

    suspend inline fun <reified T> get(path: String): T = wire.decodeFromString(raw("GET", path))
}

internal fun errorText(error: Throwable): String = when (error) {
    is CompatibilityFailure -> "This app requires Owly gateway API 0.6.x. Check the gateway version and try again."
    is GatewayFailure -> when (error.code) {
        401, 403 -> "The gateway denied this request. Check the code or your access."
        404 -> "This item or operation is unavailable on the gateway."
        409 -> "This conversation is busy or its configuration changed. Refresh and try again."
        429 -> error.retryAfterSeconds?.let { "Too many requests. Try again in $it seconds." }
            ?: "Too many requests. Try again later."
        400, 422 -> "The gateway rejected the request. Check your input."
        in 500..599 -> "The gateway could not complete this request."
        else -> "The gateway returned an unexpected response."
    }
    is javax.net.ssl.SSLException -> "The gateway certificate could not be verified."
    is IOException -> "Could not reach the gateway. Check your connection and try again."
    else -> "The gateway returned an unexpected response."
}
