// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.person
import com.serigalan.sotto.device.Channels
import com.serigalan.sotto.device.Pulses
import com.serigalan.sotto.device.pulses
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.NotifyUi
import com.serigalan.sotto.ui.Pattern
import com.serigalan.sotto.ui.Shown
import com.serigalan.sotto.ui.SoundUi
import com.serigalan.sotto.ui.Strength
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AlertsTest {
    private fun on(p: Pulses) = p.timings.filterIndexed { i, _ -> i % 2 == 1 }

    @Test fun strongerIsHarderAndLonger() {
        for (pattern in Pattern.entries) for (call in listOf(false, true)) {
            assertNull(pulses(Strength.OFF, pattern, call))
            val all = Strength.entries.drop(1).map { pulses(it, pattern, call)!! }
            all.zipWithNext { weaker, stronger -> assertTrue(stronger.amplitude > weaker.amplitude && on(stronger).sum() > on(weaker).sum()) }
        }
        assertEquals(listOf(1, 1, 2, 3), Pattern.entries.map { on(pulses(Strength.MEDIUM, it, call = false)!!).size })
    }

    @Test fun onlyACallEndsWithAPauseBeforeItStartsOver() {
        assertEquals(0, pulses(Strength.LIGHT, Pattern.DOUBLE, call = false)!!.timings.size % 2)
        assertEquals(1000L, pulses(Strength.LIGHT, Pattern.DOUBLE, call = true)!!.timings.last())
    }

    private val app = ApplicationProvider.getApplicationContext<App>()
    private val parts by lazy {
        // The first page is made on this thread, which must not just wait for it.
        while (app.opening.value !is App.Opening.Done) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        (app.opening.value as App.Opening.Done).parts
    }
    private val manager = app.getSystemService(NotificationManager::class.java)

    private fun choose(its: NotifyUi) = runBlocking {
        parts.store.write { AlertKeys(NotifyKind.MESSAGES).write(this, its) }
        parts.choices.first { it.alert(NotifyKind.MESSAGES) == its }
    }

    /** A message comes in, and what the phone shows for it. */
    private fun shownFor(text: String): Notification? = runBlocking {
        val message = parts.store.write {
            val ada = person(TestApp.ADA)
            messageQueries.add(chatWith(ada), ada, false, app.clock.now(), app.clock.now(), MessageKind.TEXT, MessageState.RECEIVED, text, Details.NONE, true, 0, null, null)
            messageQueries.lastId().executeAsOne()
        }
        parts.notifier.arrived(message)
        var tries = 0
        while (tries++ < 100) {
            manager.activeNotifications.firstOrNull { it.tag == "chat" }?.let { return@runBlocking it.notification }
            Thread.sleep(20)
        }
        null
    }

    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    @Test fun aNotificationSaysAsMuchAsWanted() {
        choose(NotifyUi())
        shownFor("Bis morgen").let { assertEquals("Ada Lovelace" to "Bis morgen", it?.title() to it?.text()) }
        manager.cancelAll()
        choose(NotifyUi(shown = Shown.NAME))
        shownFor("Geheim").let { assertEquals("Ada Lovelace" to "3 neue Nachrichten", it?.title() to it?.text()) }
        manager.cancelAll()
        choose(NotifyUi(shown = Shown.NOTHING))
        shownFor("Geheim").let { assertEquals("Sotto", it?.title()) }
        manager.cancelAll()
        choose(NotifyUi(on = false))
        assertNull(shownFor("Nichts zu sehen"))
    }

    @Test fun anotherSoundIsAnotherChannel() {
        fun channels() = manager.notificationChannels.filter { it.id.startsWith("messages.") }
        val first = Channels.forMessages(app, NotifyKind.MESSAGES, SoundUi())
        val second = Channels.forMessages(app, NotifyKind.MESSAGES, SoundUi(silent = true))
        assertNotEquals(first, second)
        assertEquals(second, channels().single().id)
        assertNull(channels().single().sound)
        // The other kind keeps its own.
        Channels.forMessages(app, NotifyKind.GROUP_MESSAGES, SoundUi())
        assertEquals(1, channels().size)
    }
}
