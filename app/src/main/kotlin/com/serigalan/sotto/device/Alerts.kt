// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.NotifyUi
import com.serigalan.sotto.ui.Pattern
import com.serigalan.sotto.ui.SoundUi
import com.serigalan.sotto.ui.Strength

/** A vibration in milliseconds, off and on by turns, beginning with off, and how hard the motor turns while on. */
internal class Pulses(val timings: LongArray, val amplitude: Int)

/**
 * The [pattern] of a [strength]. Many phones cannot vary how hard the motor turns, so a stronger vibration is also a
 * longer one. A call vibrates longer than a message, and ends with the pause before it starts over.
 */
internal fun pulses(strength: Strength, pattern: Pattern, call: Boolean): Pulses? {
    val (short, amplitude) = when (strength) {
        Strength.OFF -> return null
        Strength.LIGHT -> 60L to 90
        Strength.MEDIUM -> 130L to 170
        Strength.STRONG -> 250L to 255
    }
    val beat = if (call) short * 2 else short
    val beats = when (pattern) {
        Pattern.SHORT -> listOf(beat)
        Pattern.LONG -> listOf(beat * 3)
        Pattern.DOUBLE -> listOf(beat, beat)
        Pattern.TRIPLE -> listOf(beat, beat, beat)
    }
    val timings = beats.flatMapIndexed { i, on -> listOf(if (i == 0) 0L else 180L, on) }
    return Pulses((if (call) timings + 1000L else timings).toLongArray(), amplitude)
}

/**
 * Sounds and vibrations. The sound of a message is played by Android through the channel of its notification; the
 * ringing of a call and every vibration, whose strength a channel does not know, come from here.
 */
class Alerts(private val context: Context) {
    private var lastVibration = 0L

    /** Something that rings or vibrates until it is stopped, or has come to its end. */
    class Playing internal constructor(private val ringtone: Ringtone?, private val vibrator: Vibrator?) {
        fun stop() {
            ringtone?.stop()
            vibrator?.cancel()
        }
    }

    /** The sounds built into the phone: its ringtones for a call, its notification sounds for a message. */
    fun builtIn(kind: NotifyKind): List<SoundUi> = try {
        val manager = RingtoneManager(context).apply { setType(type(kind)) }
        val all = manager.cursor
        buildList {
            while (all.moveToNext()) {
                val title = all.getString(RingtoneManager.TITLE_COLUMN_INDEX)
                val uri = manager.getRingtoneUri(all.position)?.toString()
                if (!title.isNullOrEmpty() && uri != null) add(SoundUi(title, uri))
            }
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "cannot list the phone's sounds", e)
        emptyList()
    }

    /** Rings and vibrates for a call until stopped. */
    fun ring(kind: NotifyKind, its: NotifyUi) = Playing(play(kind, its.sound, looping = true), usage(kind)?.let { vibrate(kind, its, it, looping = true) })

    /** Vibrates for a message whose notification has just been shown. */
    fun vibrateFor(kind: NotifyKind, its: NotifyUi) {
        val now = SystemClock.elapsedRealtime()
        // Messages that arrive together, as after a time without a connection, vibrate once.
        if (now - lastVibration < TOGETHER) return
        if (vibrate(kind, its, usage(kind) ?: return, looping = false) != null) lastVibration = now
    }

    /** Lets a sound be heard once that was just chosen. */
    fun trySound(kind: NotifyKind, sound: SoundUi) = Playing(play(kind, sound, looping = false), null)

    fun tryVibration(kind: NotifyKind, its: NotifyUi) = Playing(null, vibrate(kind, its, AudioAttributes.USAGE_NOTIFICATION, looping = false))

    /**
     * What a vibration is declared as, or null when the phone is to stay still: while it is silent, and under "Do not
     * disturb", except that there Android decides whether calls may come through.
     */
    private fun usage(kind: NotifyKind): Int? {
        if (context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT) return null
        return when (context.getSystemService(NotificationManager::class.java).currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> AudioAttributes.USAGE_NOTIFICATION
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> if (kind.call) AudioAttributes.USAGE_NOTIFICATION_RINGTONE else null
            else -> null
        }
    }

    private fun vibrate(kind: NotifyKind, its: NotifyUi, usage: Int, looping: Boolean): Vibrator? {
        val pulses = pulses(its.strength, its.pattern, kind.call) ?: return null
        val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
        val amplitudes = IntArray(pulses.timings.size) { if (it % 2 == 1) pulses.amplitude else 0 }
        @Suppress("DEPRECATION") // What replaces it came with Android 13; the Kompakt runs 12.
        vibrator.vibrate(VibrationEffect.createWaveform(pulses.timings, amplitudes, if (looping) 0 else -1), attributes(usage))
        return vibrator
    }

    private fun play(kind: NotifyKind, sound: SoundUi, looping: Boolean): Ringtone? = try {
        uri(kind, sound)?.let { RingtoneManager.getRingtone(context, it) }?.apply {
            audioAttributes = attributes(if (kind.call) AudioAttributes.USAGE_NOTIFICATION_RINGTONE else AudioAttributes.USAGE_NOTIFICATION)
            isLooping = looping
            play()
        }
    } catch (e: RuntimeException) {
        // The file of a sound can be gone, for example after an update of the phone.
        Log.w(TAG, "cannot play a sound", e)
        null
    }

    companion object {
        private const val TAG = "Alerts"
        private const val TOGETHER = 3000L

        private fun type(kind: NotifyKind) = if (kind.call) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION

        internal fun uri(kind: NotifyKind, sound: SoundUi): Uri? = when {
            sound.silent -> null
            sound.uri != null -> Uri.parse(sound.uri)
            else -> RingtoneManager.getDefaultUri(type(kind))
        }

        internal fun attributes(usage: Int): AudioAttributes =
            AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    }
}
