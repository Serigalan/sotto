// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Call
import com.serigalan.sotto.core.CallStage
import com.serigalan.sotto.core.Heard
import com.serigalan.sotto.core.keepLink
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Event
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Calls from the first tap to the entry in the chat, with an engine that says what the test wants. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class CallTest : WholeApp() {
    private val test get() = parts as TestParts
    private val calling by lazy { parts.calling }
    private val call: Call? get() = calling.call.value
    private var running: Job? = null
    private var page: ActivityScenario<CallActivity>? = null

    /** The app is not linked in the tests, so what makes calls possible is begun here. */
    private fun begin() {
        waitFor("Chats")
        shadowOf(rule.activity.application as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val parts = parts
        running = parts.app.scope.launch {
            launch(Dispatchers.Default.limitedParallelism(1)) { parts.calling.run() }
            launch { parts.ringing.watch() }
        }
    }

    @After fun end() {
        page?.close()
        running?.cancel()
    }

    /** Shows the page the app wanted to open last. */
    private fun follow() {
        until { shadowOf(rule.activity.application as Application).peekNextStartedActivity() != null }
        val wanted: Intent = shadowOf(rule.activity.application as Application).nextStartedActivity
        assertEquals(CallActivity::class.java.name, wanted.component!!.className)
        page = ActivityScenario.launch(wanted)
    }

    private fun lastCall(): Event.Call? = runBlocking {
        parts.store.read {
            val chat = chatQueries.byPerson(personQueries.byAci(TestApp.ADA).executeAsOne().id).executeAsOne().id
            messageQueries.newest(chat, 1).executeAsOne().details.event as? Event.Call
        }
    }

    @Test fun someoneIsCalledFromTheChat() {
        begin()
        tap("Ada Lovelace")
        tapOn("Anrufen")
        waitFor("Ada Lovelace anrufen?")
        shot("m1-ask")
        rule.onNodeWithText("Anrufen").performClick()
        until { call?.stage == CallStage.CALLING }
        until { test.told.firstOrNull() == "call ${TestApp.ADA}" }
        follow()
        waitFor("Ruft an…")
        test.report(Heard.Moves(TestApp.ADA, Heard.Moves.What.RINGS_THERE))
        waitFor("Klingelt…")
        shot("m2-rings")
        test.report(Heard.Moves(TestApp.ADA, Heard.Moves.What.CONNECTED))
        waitFor("0:0")
        until { "mute false" in test.told }
        tap("Stumm")
        until { "mute true" in test.told }
        shot("m3-talking")
        tap("Anruf beenden")
        waitFor("Anruf beendet")
        shot("m4-over")
        until { call == null }
        assertEquals(CallResult.PLACED, lastCall()!!.result)
    }

    @Test fun aCallRingsAndIsAnswered() {
        begin()
        // The engine is there once it was needed; the call then comes as from another phone.
        parts.calling.call(runBlocking { parts.store.read { personQueries.byAci(TestApp.ADA).executeAsOne().id } })
        until { call != null }
        parts.calling.hangUp()
        until { call == null }
        test.report(Heard.Starts(TestApp.ADA, 9, outgoing = false))
        test.report(Heard.Moves(TestApp.ADA, Heard.Moves.What.RINGS_HERE))
        until { call?.stage == CallStage.INCOMING }
        val shade = shadowOf(rule.activity.getSystemService(NotificationManager::class.java))
        until { shade.size() > 0 }
        assertNotNull(shade.allNotifications.first().fullScreenIntent)
        follow()
        waitFor("Eingehender Anruf…")
        shot("m5-incoming")
        tap("Annehmen")
        waitFor("0:0")
        until { shade.size() == 0 }
        test.report(Heard.Ends(TestApp.ADA, Heard.Why.THEY_HUNG_UP))
        waitFor("Anruf beendet")
        until { lastCall()?.result == CallResult.ANSWERED }
    }

    @Test fun aLinkIsHandedOn() {
        waitFor("Chats")
        runBlocking {
            parts.store.write {
                val key = Bytes(ByteArray(16) { 1 })
                keepLink(key, Bytes(ByteArray(32)), 1)
                callLinkQueries.setLinkState("Sonntagsrunde", true, 1, key.base64())
            }
        }
        tapOn("Einstellungen")
        tap("Anruflinks")
        waitFor("Genehmigung erforderlich")
        shot("n1-links")
        tap("Anruflink öffnen")
        waitFor("https://signal.link/call/…")
        type("https://signal.link/call/#key=nichts")
        tap("Öffnen")
        waitFor("Das ist kein Anruflink.")
        retype("https://signal.link/call/#key=bcdf-ghkm")
        rule.onNodeWithText("Öffnen").performClick()
        waitFor("Sonntagsrunde")
        waitFor("In einem Chat senden")
        shot("n2-link")
        tap("In einem Chat senden")
        waitFor("Link senden an")
        rule.onAllNodesWithText("Ada Lovelace")[0].performClick()
        tap("Senden")
        waitFor("Link gesendet")
        val text = runBlocking { parts.store.read { messageQueries.newest(chatQueries.byPerson(personQueries.byAci(TestApp.ADA).executeAsOne().id).executeAsOne().id, 1).executeAsOne().body } }
        assertEquals("https://signal.link/call/#key=bcdf-ghkm", text)
    }

    @Test fun aGroupCallShowsWhoIsThere() {
        begin()
        tap("Lesekreis")
        tapOn("Anrufen")
        waitFor("Gruppenanruf starten?")
        rule.onNodeWithText("Anrufen").performClick()
        until { call?.stage == CallStage.TALKING }
        follow()
        waitFor("3 im Anruf")
        waitFor("Grace Hopper")
        shot("m6-group")
        page!!.close()
        page = null
        // Back in the chat, the call lies above every page.
        waitFor("3 im Anruf")
        shot("m7-strip")
        assertEquals(1, rule.onAllNodesWithText("Lesekreis").fetchSemanticsNodes().size - 1)
        parts.calling.hangUp()
        until { call == null }
    }
}
