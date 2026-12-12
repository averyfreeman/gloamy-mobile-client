package com.owly.mobile

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayTest {
    @Test
    fun compatiblePatchAndCapabilities() {
        val profile = GatewayProfile.parse(document("0.6.4"))
        assertFalse(profile.local)
        assertTrue(profile.has("post", "/api/chat"))
        assertFalse(profile.has("get", "/api/cron"))
        assertThrows(CompatibilityFailure::class.java) { GatewayProfile.parse(document("0.5.9")) }
        assertThrows(CompatibilityFailure::class.java) { GatewayProfile.parse("""{"openapi":null}""") }
    }

    @Test
    fun releaseOriginOnlyAllowsHttps() {
        assertEquals("https://host.example/", gatewayOrigin(" https://host.example ", false).toString())
        for (input in listOf("http://host.example", "http://127.0.0.1", "https://a:b@host.example",
            "https://host.example/path", "https://host.example/?token=x")) {
            assertThrows(IllegalArgumentException::class.java) { gatewayOrigin(input, false) }
        }
        assertEquals("127.0.0.1", gatewayOrigin("http://127.0.0.1:8000", true).host)
        assertThrows(IllegalArgumentException::class.java) { gatewayOrigin("http://host.example", true) }
        assertEquals("a%2Fb", pathSegment("a/b"))
        assertThrows(IllegalArgumentException::class.java) { pathSegment("..") }
    }

    @Test
    fun loginAndResumeUseContractFieldsAndHeaderCredentials() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(document("0.6.0")))
            server.enqueue(MockResponse().setBody(
                """{"paired":true,"token":"fixture","expires_at":"2099-01-01T00:00:00Z","ttl_secs":2592000,"client":"mobile-android"}""",
            ))
            server.enqueue(MockResponse().setBody("""{"response":"okay","model":"fixture","thread_id":"abc"}"""))
            val gateway = Gateway(server.url("/"))
            gateway.profile()
            val session = gateway.login("123456")
            val response = gateway.chat(session.token, "continue", "abc")
            assertEquals("abc", response.threadId)
            assertNull(server.takeRequest().getHeader("Authorization"))
            val pairing = server.takeRequest()
            assertEquals("123456", pairing.getHeader("X-Pairing-Code"))
            assertEquals("""{"client":"mobile-android","ttl_secs":2592000}""", pairing.body.readUtf8())
            val turn = server.takeRequest()
            assertEquals("Bearer fixture", turn.getHeader("Authorization"))
            assertEquals("""{"message":"continue","session_id":"abc"}""", turn.body.readUtf8())
        }
    }

    @Test
    fun httpTurnIsNotReplayedAfterServiceUnavailable() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setBody("""{"response":"duplicate","model":"fixture","thread_id":"abc"}"""))
            val failure = runCatching { Gateway(server.url("/")).chat("fixture", "hello", null) }.exceptionOrNull()
            assertEquals(503, (failure as? GatewayFailure)?.code)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun socketUsesBearerAndAcceptsDoneOnlyGateway() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text == """{"type":"message","content":"hello"}""") {
                        webSocket.send("""{"type":"done","full_response":"world"}""")
                    } else {
                        webSocket.close(1002, null)
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }
            }))
            val events = Gateway(server.url("/")).socketTurn("fixture", "hello").toList()
            val request = server.takeRequest()
            assertEquals("/ws/chat", request.path)
            assertEquals("Bearer fixture", request.getHeader("Authorization"))
            assertEquals(ChatTurn("world", complete = true), ChatTurn().accept(events.single()))
        }
    }

    @Test
    fun reducerReconcilesPartialTextAndRepeatedToolNames() {
        val turn = ChatTurn().accept(SocketEvent("chunk", content = "partial "))
            .accept(SocketEvent("tool_call", name = "lookup"))
            .accept(SocketEvent("tool_call", name = "lookup"))
            .accept(SocketEvent("tool_result", name = "lookup", output = "first"))
            .accept(SocketEvent("done", fullResponse = "final"))
        assertEquals(
            ChatTurn("final", listOf(ToolActivity("lookup", "first"), ToolActivity("lookup")), complete = true),
            turn,
        )
        assertThrows(InterruptedTurn::class.java) { ChatTurn().accept(SocketEvent("chunk")) }
    }

    private fun document(version: String) = """
        {"openapi":"3.1.0","info":{"version":"$version"},"paths":{
            "/api/auth/login":{"post":{}},
            "/api/auth/session":{"get":{}},
            "/api/auth/logout":{"post":{}},
            "/api/chat":{"post":{}}
        }}
    """.trimIndent()
}
