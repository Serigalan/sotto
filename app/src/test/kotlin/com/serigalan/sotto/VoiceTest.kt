// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.serigalan.sotto.device.VoicePlayer
import com.serigalan.sotto.ui.R
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    private val told = ArrayList<Int>()
    private val player = VoicePlayer(app, scope, { 1f }, {}) { told += it }

    @Before fun eachLastsASecond() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(1_000, 0) }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
    }

    @After fun quiet() {
        player.stop()
        scope.cancel()
    }

    private fun until(done: () -> Boolean) {
        val since = System.nanoTime()
        while (!done()) {
            check(System.nanoTime() - since < 10_000_000_000) { "waited in vain" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun play(next: suspend (Long) -> Long? = { null }) {
        player.play(1, { ByteArray(8) }, next)
        until { player.playing.value != null }
    }

    @Test fun whoeverHearsNothingIsToldWhy() {
        play()
        assertEquals(emptyList<Int>(), told)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        play()
        assertEquals(listOf(R.string.media_volume_zero), told)
        // It plays all the same, since only then the keys set this volume.
        assertNotNull(player.playing.value)
    }

    @Test fun whatCannotBePlayedIsSaidSo() {
        player.play(1, { null }, { null })
        until { told.isNotEmpty() }
        ShadowMediaPlayer.setMediaInfoProvider { null }
        player.play(1, { ByteArray(8) }, { null })
        until { told.size == 2 }
        assertEquals(listOf(R.string.cannot_play, R.string.cannot_play), told)
        assertNull(player.playing.value)
    }

    @Test fun itMakesRoomForACallButNotForANotification() {
        play()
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
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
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
