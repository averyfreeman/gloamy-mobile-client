package com.owly.mobile

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class ConversationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val requests = CopyOnWriteArrayList<String>()

    @After
    fun clearSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        KeystoreSessionStore(context).clear()
    }

    @Test
    fun pairsAndChatsOnLocalGateway() {
        smoke(local = true)
    }

    @Test
    fun pairsAndOpensSharedThread() {
        smoke(local = false)
    }

    private fun smoke(local: Boolean) {
        MockWebServer().use { fixture ->
            fixture.dispatcher = dispatcher(local)
            fixture.start()
            val url = "http://127.0.0.1:${fixture.port}"
            waitFor("Gateway URL")
            compose.onNodeWithText("Gateway URL").performTextInput(url)
            compose.onNodeWithText("Pairing code or invitation").performTextInput(
                if (local) "123456" else "owly_fixture_invitation",
            )
            compose.onNodeWithText("Pair").performClick()
            waitFor("Message")
            compose.onNodeWithText("Message").performTextInput("Hello")
            compose.onNodeWithText("Send").performClick()
            waitFor("Fixture reply")
            compose.onNodeWithText("Fixture reply").assertIsDisplayed()
            if (local) {
                assertTrue("/ws/chat" in requests)
                assertTrue("/api/chat" !in requests)
            } else {
                assertTrue("/api/chat" in requests)
                compose.onNodeWithText("History").performClick()
                waitFor("Fixture thread")
                compose.onNodeWithText("Fixture thread").performClick()
                waitFor("Saved reply")
                compose.onNodeWithText("Saved reply").assertIsDisplayed()
            }
            compose.activityRule.scenario.recreate()
            waitFor("Send")
            compose.onNodeWithText("Settings").performClick()
            waitFor("Sign out")
            compose.onNodeWithText("Status and cost").performClick()
            waitFor("Authenticated · true")
            compose.onNodeWithText("Settings").performClick()
            waitFor("Sign out")
            compose.onNodeWithText("Sign out").performClick()
            waitFor("Pair")
            assertTrue("/api/auth/session" in requests)
            assertTrue("/api/auth/logout" in requests)
        }
    }

    private fun waitFor(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun dispatcher(local: Boolean) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            requests.add(path)
            if (path in protected && request.getHeader("Authorization") != "Bearer fixture-session") {
                return MockResponse().setResponseCode(401)
            }
            return when (path) {
                "/api/openapi.json" -> reply(openApi(local))
                "/health" -> reply("""{"status":"ok"}""")
                "/api/auth/login" -> {
                    val expected = if (local) "123456" else "owly_fixture_invitation"
                    if (request.getHeader("X-Pairing-Code") != expected ||
                        request.body.readUtf8() != """{"client":"mobile-android","ttl_secs":2592000}"""
                    ) MockResponse().setResponseCode(403)
                    else reply(
                        """{"paired":true,"token":"fixture-session","expires_at":"2099-01-01T00:00:00Z",
                            "client":"mobile-android","ttl_secs":2592000}""",
                    )
                }
                "/api/auth/session" -> reply("""{"authenticated":true}""")
                "/api/auth/logout" -> reply("""{"logged_out":true}""")
                "/ws/chat" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text == """{"type":"message","content":"Hello"}""") {
                            webSocket.send("""{"type":"done","full_response":"**Fixture reply**"}""")
                        } else webSocket.close(1002, null)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                })
                "/api/status" -> reply("""{"authenticated":true}""")
                "/api/chat" -> reply("""{"response":"**Fixture reply**","model":"fixture","thread_id":"fixture-thread"}""")
                "/api/history" -> reply("""
                    {"history":[{"id":"fixture-thread","title":"Fixture thread","message_count":2,
                    "created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"}]}
                """.trimIndent())
                "/api/session/fixture-thread" -> reply("""
                    {"thread_id":"fixture-thread","messages":[{"role":"assistant","content":"Saved reply"}]}
                """.trimIndent())
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun reply(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun openApi(local: Boolean): String {
        val ws = if (local) ""","/ws/chat":{"get":{}}""" else ""
        return """
            {"openapi":"3.1.0","info":{"version":"0.6.0"},"paths":{
                "/health":{"get":{}},
                "/api/auth/login":{"post":{}},
                "/api/auth/session":{"get":{}},
                "/api/auth/logout":{"post":{}},
                "/api/chat":{"post":{}},
                "/api/status":{"get":{}},
                "/api/history":{"get":{}},
                "/api/session/{thread_id}":{"get":{}}$ws
            }}
        """.trimIndent()
    }

    private companion object {
        val protected = setOf(
            "/api/auth/session", "/api/auth/logout", "/ws/chat", "/api/chat", "/api/history", "/api/status",
            "/api/session/fixture-thread",
        )
    }
}
