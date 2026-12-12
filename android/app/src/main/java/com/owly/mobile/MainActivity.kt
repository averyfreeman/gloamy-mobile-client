package com.owly.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

class MainActivity : ComponentActivity() {
    private val model by viewModels<OwlyViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            OwlyTheme { OwlyApp(state, model) }
        }
    }

    override fun onStart() {
        super.onStart()
        model.foreground()
    }
}

private val light = lightColorScheme(
    background = Color(0xFFF3F1EE), surface = Color.White, onSurface = Color(0xFF171717),
    onBackground = Color(0xFF171717), primary = Color(0xFF39312E), onPrimary = Color.White,
    secondaryContainer = Color(0xFFE8E6E3), onSecondaryContainer = Color(0xFF242220),
)
private val dark = darkColorScheme(
    background = Color(0xFF1C1B1A), surface = Color(0xFF252423), onSurface = Color(0xFFE8E6E3),
    onBackground = Color(0xFFE8E6E3), primary = Color(0xFFFFDCCF), onPrimary = Color(0xFF30211C),
    secondaryContainer = Color(0xFF393533), onSecondaryContainer = Color(0xFFF3F1EE),
)

@Composable
private fun OwlyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}

@Composable
private fun OwlyApp(state: OwlyState, model: OwlyViewModel) {
    if (!state.sessionActive) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
            ConnectScreen(state, model, Modifier.padding(padding).consumeWindowInsets(padding).imePadding())
        }
        return
    }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val destinations = listOf(
        "Chat" to Icons.Outlined.ChatBubbleOutline,
        "History" to Icons.Outlined.History,
        "Settings" to Icons.Outlined.Settings,
    )
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar {
                destinations.forEach { (route, icon) ->
                    NavigationBarItem(
                        selected = entry?.destination?.route == route,
                        onClick = {
                            nav.navigate(route) {
                                popUpTo("Chat")
                                launchSingleTop = true
                            }
                        },
                        icon = { Icon(icon, contentDescription = null) },
                        label = { Text(route) },
                        alwaysShowLabel = true,
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = "Chat",
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
        ) {
            composable("Chat") { ChatScreen(state, model) }
            composable("History") {
                HistoryScreen(state, model) {
                    if (!nav.popBackStack("Chat", false)) nav.navigate("Chat")
                }
            }
            composable("Settings") {
                SettingsScreen(state, model) { route -> nav.navigate(route) }
            }
            composable("Status and cost") { model.access()?.let { StatusScreen(it) } }
            composable("Memory") { model.access()?.let { MemoryScreen(it) } }
            composable("Schedules") { model.access()?.let { ScheduleScreen(it) } }
            composable("Configuration") { model.access()?.let { ConfigScreen(it) } }
            composable("OpenAI") { model.access()?.let { OwnerScreen(it) } }
        }
    }
}

@Composable
private fun ConnectScreen(state: OwlyState, model: OwlyViewModel, modifier: Modifier) {
    var origin by remember { mutableStateOf(state.origin) }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(state.origin) { if (origin.isEmpty()) origin = state.origin }
    LazyColumn(
        modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Heading("Connect to Owly") }
        if (state.starting) item { CircularProgressIndicator() } else {
            item {
                OutlinedTextField(
                    origin, { origin = it }, Modifier.fillMaxWidth(), label = { Text("Gateway URL") },
                    placeholder = { Text("https://gateway.example") }, singleLine = true,
                    enabled = !state.connectionBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
            item {
                OutlinedTextField(
                    code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Pairing code or invitation") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    enabled = !state.connectionBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
            item {
                Button(
                    onClick = { model.pair(origin, code); code = "" },
                    enabled = !state.connectionBusy && origin.isNotBlank() && code.isNotBlank(),
                ) { Text("Pair") }
                if (state.origin.isNotBlank()) {
                    TextButton(onClick = model::refresh, enabled = !state.connectionBusy) { Text("Reconnect") }
                    TextButton(onClick = model::signOut, enabled = !state.connectionBusy) { Text("Sign out") }
                }
            }
            if (state.connectionBusy) item { CircularProgressIndicator() }
            state.connectionError?.let { item { Feedback(it) } }
        }
    }
}

@Composable
private fun ChatScreen(state: OwlyState, model: OwlyViewModel) {
    var prompt by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(state.entries.size) {
        if (state.entries.isNotEmpty()) list.animateScrollToItem(state.entries.lastIndex)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Heading("Chat")
            TextButton(onClick = { model.newChat(); prompt = "" }, enabled = !state.chatBusy) { Text("New chat") }
        }
        if (state.profile?.local == true && state.threadId == null) {
            Text("Single-turn replies. These messages aren’t saved to history.", style = MaterialTheme.typography.bodySmall)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.entries.isEmpty()) {
                Text("Send a message to get started.", Modifier.align(Alignment.Center))
            }
            LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.entries) { entry -> ChatCard(entry) }
            }
        }
        if (state.chatBusy) Text("Waiting for reply…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        state.chatError?.let { Feedback(it) }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                prompt,
                { prompt = it },
                Modifier.weight(1f),
                label = { Text("Message") },
                maxLines = 5,
            )
            TextButton(
                onClick = {
                    if (prompt.trim().encodeToByteArray().size <= 32_768) {
                        model.send(prompt)
                        prompt = ""
                    } else model.send(prompt)
                },
                enabled = prompt.isNotBlank() && !state.chatBusy && !state.connectionBusy,
            ) { Text("Send") }
        }
    }
}

@Composable
private fun ChatCard(entry: ChatEntry) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (entry.role == "user") "You" else "Owly", style = MaterialTheme.typography.labelLarge)
            if (entry.role == "assistant") Text(markdown(entry.text)) else Text(entry.text)
            entry.tools.forEach { tool ->
                var expanded by remember(tool.name) { mutableStateOf(false) }
                TextButton(onClick = { expanded = !expanded }, enabled = tool.output != null) {
                    Text(if (tool.output == null) "${tool.name} running…" else tool.name)
                }
                if (expanded) tool.output?.let { Text(it) }
            }
        }
    }
}

private val inlineMarkup = Regex("(`[^`]+`|\\*\\*[^*]+\\*\\*|\\*[^*]+\\*|!?\\[([^]]+)]\\(([^)]+)\\))")
internal fun markdown(text: String) = buildAnnotatedString {
    var codeBlock = false
    text.lines().forEachIndexed { index, raw ->
        if (raw.startsWith("```")) {
            codeBlock = !codeBlock
            return@forEachIndexed
        }
        if (index > 0 && length > 0) append('\n')
        if (codeBlock) {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(raw) }
            return@forEachIndexed
        }
        val heading = Regex("^#{1,6} (.+)$").matchEntire(raw)
        if (heading != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(heading.groupValues[1]) }
            return@forEachIndexed
        }
        val line = raw.replace(Regex("^[-*] "), "• ")
        var offset = 0
        inlineMarkup.findAll(line).forEach { match ->
            append(line.substring(offset, match.range.first))
            val value = match.value
            when {
                value.startsWith("`") -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                    append(value.drop(1).dropLast(1))
                }
                value.startsWith("**") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(value.drop(2).dropLast(2))
                }
                value.startsWith("*") -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(value.drop(1).dropLast(1))
                }
                else -> append(match.groupValues[2])
            }
            offset = match.range.last + 1
        }
        append(line.substring(offset))
    }
}

@Composable
private fun HistoryScreen(state: OwlyState, model: OwlyViewModel, onOpened: () -> Unit) {
    LaunchedEffect(state.profile) { model.loadHistory() }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Heading("History")
                TextButton(onClick = model::loadHistory, enabled = !state.historyBusy) { Text("Refresh") }
            }
        }
        if (state.historyBusy) item { CircularProgressIndicator() }
        state.historyError?.let { item { Feedback(it) } }
        if (state.history.isEmpty() && !state.historyBusy && state.historyError == null) {
            item { Text(if (state.profile?.has("get", "/api/history") == true) "No saved threads." else "History is unavailable.") }
        }
        items(state.history, key = { it.id }) { thread ->
            TextButton(
                onClick = { model.openThread(thread.id, onOpened) },
                enabled = !state.historyBusy && !state.chatBusy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(thread.title.ifBlank { "Untitled thread" }) }
            HorizontalDivider()
        }
    }
}

@Composable
private fun SettingsScreen(state: OwlyState, model: OwlyViewModel, navigate: (String) -> Unit) {
    val profile = state.profile ?: return
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Heading("Settings"); Text(state.origin) }
        item {
            SettingLink("Status and cost", profile.has("get", "/api/status"), navigate)
            SettingLink("Memory", profile.has("get", "/api/memory"), navigate)
            SettingLink("Schedules", profile.has("get", "/api/cron"), navigate)
            SettingLink("Configuration", profile.has("get", "/api/config"), navigate)
            SettingLink("OpenAI", !profile.local && profile.has("post", "/api/auth/owner/exchange") &&
                profile.has("get", credentialPath), navigate)
        }
        item {
            Button(onClick = model::signOut, enabled = !state.connectionBusy) { Text("Sign out") }
        }
    }
}

@Composable
private fun SettingLink(label: String, supported: Boolean, navigate: (String) -> Unit) {
    TextButton(onClick = { navigate(label) }, enabled = supported) {
        Text(if (supported) label else "$label · Unavailable on this gateway")
    }
}

@Composable
internal fun Heading(text: String) {
    Text(text, Modifier.padding(vertical = 12.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
}

@Composable
internal fun Feedback(text: String) {
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}
