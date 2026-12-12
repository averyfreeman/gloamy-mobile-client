package com.owly.mobile

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LaunchTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun opensPairingScreen() {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Gateway URL").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Connect to Owly").assertIsDisplayed()
        compose.onNodeWithText("Pair").assertIsDisplayed()
    }

    @Test
    fun encryptsAndClearsSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = KeystoreSessionStore(context)
        val session = SavedSession("https://gateway.example/", "fixture-only", "2099-01-01T00:00:00Z")
        try {
            store.save(session)
            assertEquals(session.token, store.read()?.token)
            val raw = context.noBackupFilesDir.resolve("gateway-session").readBytes().decodeToString()
            check("fixture-only" !in raw)
        } finally {
            store.clear()
        }
        assertNull(store.read())
    }
}
