package com.owly.mobile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val ownerPath = "/api/auth/owner"
internal const val credentialPath = "/api/providers/openai-api/credential"
private const val codexPath = "/api/providers/openai-codex"
private const val oauthPath = "$codexPath/oauth"

@Serializable
internal class OwnerCode(val code: String)
@Serializable
internal class OwnerSession(@SerialName("access_token") val token: String, @SerialName("expires_at") val expiresAt: String)
@Serializable
internal class KeyInput(@SerialName("api_key") val key: String)
@Serializable
internal data class CredentialState(val configured: Boolean, val source: String, val selected: Boolean, val stored: Boolean)
@Serializable
internal data class VerificationState(val status: String, val source: String, val selected: Boolean)
@Serializable
internal class OAuthFlow(
    val id: String,
    val status: String,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)
@Serializable
internal data class ModelChoice(val id: String, val label: String)
@Serializable
internal data class ModelChoices(
    val models: List<ModelChoice>,
    val connected: Boolean,
    @SerialName("selected_model") val selectedModel: String? = null,
)
@Serializable
internal data class ModelInput(val model: String, @SerialName("use_as_default") val useAsDefault: Boolean)

@Composable
internal fun OwnerScreen(access: GatewayAccess) {
    val gateway = access.gateway
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var owner by remember { mutableStateOf<OwnerSession?>(null) }
    var credential by remember { mutableStateOf<CredentialState?>(null) }
    var verification by remember { mutableStateOf<String?>(null) }
    var flow by remember { mutableStateOf<OAuthFlow?>(null) }
    var models by remember { mutableStateOf<ModelChoices?>(null) }
    var code by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var pollAttempt by remember { mutableIntStateOf(0) }

    fun lock() {
        flow = null
        models = null
        owner = null
        credential = null
        verification = null
        key = ""
    }

    fun fail(error: Exception) {
        if (error is GatewayFailure && error.code == 401) {
            lock()
            status = "The host-owner code or session was rejected. Enter a new code."
        } else status = errorText(error)
    }

    fun operate(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                busy = false
            }
        }
    }

    val active = owner
    val activeFlow = flow
    val activeFlowId = activeFlow?.takeIf { it.status == "pending" }?.id
    val cleanup = remember { OwnerCleanup(gateway) }
    cleanup.owner = active
    cleanup.flowId = activeFlowId
    DisposableEffect(cleanup) { onDispose { cleanup.revoke() } }

    LaunchedEffect(active?.token) {
        if (active == null) return@LaunchedEffect
        val remaining = runCatching { Duration.between(Instant.now(), Instant.parse(active.expiresAt)).toMillis() }
            .getOrDefault(0)
        delay(remaining.coerceIn(0, 900_000))
        cleanup.revoke()
        lock()
        status = "The host-owner session expired."
    }

    LaunchedEffect(active?.token, activeFlowId, pollAttempt) {
        if (active == null || activeFlow == null || activeFlowId == null) return@LaunchedEffect
        var pending = true
        try {
            val expires = activeFlow.expiresAt?.let(Instant::parse)
            while (pending) {
                delay(3_000)
                if (expires != null && !expires.isAfter(Instant.now())) {
                    flow = null
                    status = "The ChatGPT code expired."
                    break
                }
                val next = gateway.decode<OAuthFlow>("GET", "$oauthPath/${pathSegment(activeFlowId)}", active.token)
                flow = next
                pending = next.status == "pending"
                if (!pending) {
                    status = oauthStatus(next.status)
                    if (next.status == "success") {
                        models = gateway.decode("GET", "$codexPath/models", active.token)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.time.format.DateTimeParseException) {
            try {
                gateway.raw("DELETE", "$oauthPath/${pathSegment(activeFlowId)}", active.token)
            } catch (_: java.io.IOException) {
                // The gateway also expires the authorization flow.
            }
            flow = null
            status = "The gateway returned an invalid ChatGPT sign-in expiry."
        } catch (e: Exception) {
            fail(e)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Heading("OpenAI")
        status?.let { Text(it) }
        if (busy) CircularProgressIndicator()
        if (!gateway.isSecure) {
            Text("Owner settings require HTTPS.")
            return@Column
        }
        if (active == null) {
            Text("Run owlyd owner-code on the gateway host and enter its one-time code.")
            SecretField(code, { code = it }, "Host-owner code")
            Button(enabled = code.isNotBlank() && !busy, onClick = {
                val body = wire.encodeToString(OwnerCode(code.trim()))
                code = ""
                operate {
                    val session = gateway.decode<OwnerSession>("POST", "$ownerPath/exchange", body = body)
                    val expires = runCatching { Instant.parse(session.expiresAt) }.getOrNull()
                    if (expires == null || !expires.isAfter(Instant.now())) throw GatewayFailure(401)
                    cleanup.owner = session
                    owner = session
                    gateway.raw("GET", "$ownerPath/session", session.token)
                    credential = gateway.decode("GET", credentialPath, session.token)
                    if (access.profile.has("get", "$codexPath/models")) {
                        models = gateway.decode("GET", "$codexPath/models", session.token)
                    }
                }
            }) { Text("Unlock settings") }
            return@Column
        }

        Text("API key", style = MaterialTheme.typography.titleMedium)
        credential?.let {
            val source = when (it.source) {
                "environment" -> "Host environment"
                "config" -> "Gateway configuration"
                else -> "None"
            }
            Text(if (it.configured) "Configured · $source" else "No key configured")
            Text(if (it.selected) "Selected for chat" else "Another provider is selected for chat")
            if (it.source == "environment") Text("Manage the environment key on the gateway host.")
        }
        if (access.profile.has("put", credentialPath)) {
            SecretField(key, { key = it }, "OpenAI API key")
            Button(enabled = key.isNotBlank() && !busy, onClick = {
                val body = wire.encodeToString(KeyInput(key.trim()))
                key = ""
                operate {
                    credential = gateway.decode("PUT", credentialPath, active.token, body)
                    verification = null
                }
            }) { Text("Save key") }
        }
        if (access.profile.has("post", "$credentialPath/verify")) {
            TextButton(enabled = !busy, onClick = {
                operate {
                    val result = gateway.decode<VerificationState>("POST", "$credentialPath/verify", active.token)
                    verification = when (result.status) {
                        "verified" -> "Key verified."
                        "invalid_credential" -> "OpenAI rejected the key."
                        "insufficient_permissions" -> "The key cannot access the models endpoint."
                        "not_configured" -> "No key is configured on the gateway."
                        else -> "Could not reach the verification service."
                    }
                }
            }) { Text("Verify key") }
        }
        verification?.let { Text(it) }
        if (credential?.stored == true && access.profile.has("delete", credentialPath)) {
            TextButton(enabled = !busy, onClick = { confirmClear = true }) { Text("Remove gateway-stored key") }
        }
        if (confirmClear) {
            ConfirmDeletion("Remove API key", "Gateway configuration", { confirmClear = false }) {
                confirmClear = false
                operate {
                    credential = gateway.decode("DELETE", credentialPath, active.token)
                    verification = null
                }
            }
        }
        HorizontalDivider()

        Text("ChatGPT sign-in", style = MaterialTheme.typography.titleMedium)
        Text(if (models?.connected == true) "Connected" else "Connect an account in your browser.")
        if (access.profile.has("post", oauthPath) && activeFlowId == null) {
            Button(enabled = !busy, onClick = {
                operate {
                    val started = gateway.decode<OAuthFlow>("POST", oauthPath, active.token)
                    if (started.status == "pending") cleanup.flowId = started.id
                    flow = started
                }
            }) { Text("Start ChatGPT sign-in") }
        }
        if (activeFlowId != null) {
            activeFlow.userCode?.let { Text("Verification code · $it") }
            val uri = activeFlow.verificationUri?.toHttpUrlOrNull()?.takeIf {
                it.isHttps && it.username.isEmpty() && it.password.isEmpty()
            }
            if (uri != null) {
                TextButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri.toString())))
                    } catch (_: ActivityNotFoundException) {
                        status = "No browser is available to open this link."
                    }
                }) { Text("Open verification in browser") }
            }
            if (status != null) {
                TextButton(onClick = { status = null; pollAttempt++ }) { Text("Retry status check") }
            }
            TextButton(enabled = !busy, onClick = {
                operate {
                    gateway.raw("DELETE", "$oauthPath/${pathSegment(activeFlowId)}", active.token)
                    flow = null
                    status = "ChatGPT sign-in cancelled."
                }
            }) { Text("Cancel sign-in") }
        }
        if (models?.connected == true && access.profile.has("post", "$codexPath/model")) {
            Text("Default model", style = MaterialTheme.typography.titleMedium)
            models?.models.orEmpty().forEach { model ->
                val selected = model.id == models?.selectedModel
                TextButton(
                    enabled = !busy && !selected,
                    onClick = {
                        operate {
                            gateway.raw("POST", "$codexPath/model", active.token,
                                wire.encodeToString(ModelInput(model.id, true)))
                            models = gateway.decode("GET", "$codexPath/models", active.token)
                        }
                    },
                ) { Text(if (selected) "${model.label} · Selected" else model.label) }
            }
        }
        TextButton(enabled = !busy, onClick = { cleanup.revoke(); lock() }) { Text("Lock owner settings") }
    }
}

@Composable
private fun SecretField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
}

private fun oauthStatus(status: String): String = when (status) {
    "success" -> "ChatGPT is connected."
    "expired" -> "The ChatGPT code expired."
    "cancelled" -> "ChatGPT sign-in cancelled."
    else -> "ChatGPT sign-in did not complete."
}

private class OwnerCleanup(private val gateway: Gateway) {
    var owner: OwnerSession? = null
    var flowId: String? = null

    fun revoke() {
        val session = owner ?: return
        val pending = flowId
        owner = null
        flowId = null
        CoroutineScope(Dispatchers.IO).launch {
            if (pending != null) {
                withTimeoutOrNull(2_000) {
                    try {
                        gateway.raw("DELETE", "$oauthPath/${pathSegment(pending)}", session.token)
                    } catch (_: java.io.IOException) {
                    }
                }
            }
            withTimeoutOrNull(3_000) {
                try {
                    gateway.raw("POST", "$ownerPath/logout", session.token)
                } catch (_: java.io.IOException) {
                }
            }
        }
    }
}
