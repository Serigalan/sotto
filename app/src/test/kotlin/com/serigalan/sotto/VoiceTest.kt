// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.test.core.app.ApplicationProvider
import com.serigalan.sotto.core.NewFile
import com.serigalan.sotto.device.Unheard
import com.serigalan.sotto.device.VoicePlayer
import com.serigalan.sotto.device.VoiceRecorder
import com.serigalan.sotto.model.AttachmentKind
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowMediaPlayer

/** What the phone does with the sound of a voice note. */
@RunWith(RobolectricTestRunner::class)
class VoiceTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(Dispatchers.Default)
    private val told = ArrayList<Unheard>()
    private val made = ArrayList<MediaPlayer>()
    private val player = VoicePlayer(app, scope, { 1f }, {}) { told += it }
    private val sounding get() = made.lastOrNull()?.let { shadowOf(it).state == ShadowMediaPlayer.State.STARTED } == true

    @Before fun eachLastsASecond() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(1_000, 0) }
        ShadowMediaPlayer.setCreateListener { new, _ -> made += new }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
    }

    @After fun quiet() {
        player.stop()
        scope.cancel()
    }

    private fun pass(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun until(done: () -> Boolean) {
        val since = System.nanoTime()
        while (!done()) {
            check(System.nanoTime() - since < LONG * 1_000_000) { "waited in vain" }
            pass(0)
            Thread.sleep(5)
        }
    }

    private fun play(next: suspend (Long) -> Long? = { null }) {
        player.play(1, { ByteArray(8) }, next)
        until { player.playing.value != null }
    }

    @Test fun withoutVolumeItWaitsUntilItIsTurnedUp() {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        play()
        pass(5_000)
        assertEquals(listOf(Unheard.NO_VOLUME), told)
        assertFalse(sounding)
        // The speed can be chosen meanwhile, which must not make it begin.
        player.faster()
        assertFalse(sounding)
        player.turnUp()
        assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 3, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        until { pass(50); sounding }
        assertEquals(1L to 1.5f, player.playing.value?.run { file to speed })
    }

    @Test fun itDoesNotBeginOutOfTheBlueLater() {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        play()
        pass(30_000)
        assertNull(player.playing.value)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
        pass(1_000)
        assertFalse(sounding)
        assertEquals(listOf(Unheard.NO_VOLUME), told)
    }

    @Test fun whoeverStopsItMeanwhileHearsNoMoreOfIt() {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        play()
        player.stop()
        player.turnUp()
        pass(1_000)
        assertFalse(sounding)
        assertEquals(listOf(Unheard.NO_VOLUME), told)
    }

    @Test fun whatCannotBePlayedIsSaidSo() {
        player.play(1, { null }, { null })
        until { told.isNotEmpty() }
        ShadowMediaPlayer.setMediaInfoProvider { null }
        player.play(1, { ByteArray(8) }, { null })
        until { told.size == 2 }
        assertEquals(listOf(Unheard.BROKEN, Unheard.BROKEN), told)
        assertNull(player.playing.value)
    }

    @Test fun itMakesRoomForACallButNotForANotification() {
        play()
        until { sounding }
        assertEquals(emptyList<Unheard>(), told)
        val asked = shadowOf(audio).lastAudioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, asked.audioFocusRequest.focusGain)
        asked.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertNotNull(player.playing.value)
        asked.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertNull(player.playing.value)
        assertEquals(asked.audioFocusRequest, shadowOf(audio).lastAbandonedAudioFocusRequest)
    }

    @Test fun musicWaitsUntilTheLastOneIsOver() {
        play { file -> if (file < 3) file + 1 else null }
        val heard = LinkedHashSet<Long>()
        until {
            pass(50)
            val file = player.playing.value?.file
            if (file != null) {
                heard += file
                assertNull(shadowOf(audio).lastAbandonedAudioFocusRequest)
            }
            file == null && 3L in heard
        }
        assertEquals(listOf(1L, 2L, 3L), heard.toList())
        assertNotNull(shadowOf(audio).lastAbandonedAudioFocusRequest)
    }
}

/** The same as whoever holds the phone meets it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class VoiceInChatTest : WholeApp() {
    @Test fun oneTapMakesItHeard() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 0) }
        val audio = rule.activity.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        waitFor("Ada Lovelace")
        runBlocking {
            val chat = parts.store.read { chatQueries.overview().executeAsList().first { it.title == "Ada Lovelace" }.id }
            val sound = parts.media.keep(ByteArray(64).inputStream())
            parts.engine.chatting.write(chat, "", files = listOf(NewFile(sound, AttachmentKind.VOICE, VoiceRecorder.TYPE, duration = 60_000)))
        }
        tap("Ada Lovelace")
        waitFor("Sprachnachricht")
        tapOn("Abspielen")
        waitFor("Die Medienlautstärke steht auf null")
        shot("v1-no-volume")
        // It asks for the sound of the phone right before it begins.
        assertNull(shadowOf(audio).lastAudioFocusRequest)
        tap("Lauter")
        assertTrue(audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0)
        until {
            // The clock of the main thread stands still otherwise, and with it the look at the volume now and then.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            shadowOf(audio).lastAudioFocusRequest != null
        }
        tapOn("Anhalten")
        until { parts.player.playing.value == null }
    }
}
