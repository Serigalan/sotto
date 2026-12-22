// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.PowerManager
import android.util.Log
import com.serigalan.sotto.core.OtherCalls
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.RouteUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The sound of a call: that it has the phone for itself, where it comes from, and that the display is off while the
 * phone is held to the ear.
 */
class CallAudio(private val context: Context, /** A call over the mobile network begins, for which ours has to make room. */ private val onOther: () -> Unit) : OtherCalls {
    /** What the sound can come from, and from where it does. */
    class Routes(val all: List<RouteUi> = emptyList(), val chosen: RouteUi? = null)

    private val audio = context.getSystemService(AudioManager::class.java)
    private val now = MutableStateFlow(Routes())
    val routes: StateFlow<Routes> = now
    private var on = false

    private val ear = context.getSystemService(PowerManager::class.java).run {
        if (isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "sotto:ear").apply { setReferenceCounted(false) } else null
    }
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { }.build()
    private var tone: ToneGenerator? = null

    private val changes = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            // Whoever puts on headphones in the middle of a call wants to hear it there.
            devices().find { device -> kind(device).let { it == RouteUi.Kind.BLUETOOTH || it == RouteUi.Kind.HEADSET } && added.any { it.type == device.type } }?.let(audio::setCommunicationDevice)
            look()
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = look()
    }
    private val moved = AudioManager.OnCommunicationDeviceChangedListener { look() }
    private val mode = AudioManager.OnModeChangedListener { if (on && it == AudioManager.MODE_IN_CALL) onOther() }

    override fun talking(): Boolean = audio.mode == AudioManager.MODE_IN_CALL

    @Synchronized
    fun begin() {
        if (on) return
        on = true
        audio.requestAudioFocus(focus)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        audio.registerAudioDeviceCallback(changes, null)
        audio.addOnCommunicationDeviceChangedListener(context.mainExecutor, moved)
        audio.addOnModeChangedListener(context.mainExecutor, mode)
        val first = devices().sortedBy { kind(it).order }.firstOrNull()
        if (first != null) audio.setCommunicationDevice(first)
        look()
    }

    @Synchronized
    fun end() {
        if (!on) return
        on = false
        waitTone(false)
        audio.unregisterAudioDeviceCallback(changes)
        audio.removeOnCommunicationDeviceChangedListener(moved)
        audio.removeOnModeChangedListener(mode)
        audio.clearCommunicationDevice()
        audio.mode = AudioManager.MODE_NORMAL
        audio.abandonAudioFocusRequest(focus)
        now.value = Routes()
        hold(false)
    }

    fun choose(id: Int) {
        devices().find { it.id == id }?.let(audio::setCommunicationDevice)
        look()
    }

    fun loud(on: Boolean) = devices().find { kind(it) == if (on) RouteUi.Kind.SPEAKER else RouteUi.Kind.PHONE }?.let { choose(it.id) } ?: Unit

    /** What one hears while it rings at the other end. */
    @Synchronized
    fun waitTone(on: Boolean) {
        if (on == (tone != null)) return
        tone?.release()
        tone = if (on) try {
            ToneGenerator(AudioManager.STREAM_VOICE_CALL, VOLUME).apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) }
        } catch (e: RuntimeException) {
            Log.w("Sotto", "no tone", e)
            null
        } else null
    }

    private fun devices(): List<AudioDeviceInfo> = audio.availableCommunicationDevices.distinctBy { it.type to it.productName }

    private fun kind(device: AudioDeviceInfo): RouteUi.Kind = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteUi.Kind.PHONE
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> RouteUi.Kind.SPEAKER
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> RouteUi.Kind.HEADSET
        else -> RouteUi.Kind.BLUETOOTH
    }

    /** Which is taken by itself, if there are several. */
    private val RouteUi.Kind.order get() = when (this) {
        RouteUi.Kind.HEADSET -> 0
        RouteUi.Kind.BLUETOOTH -> 1
        RouteUi.Kind.PHONE -> 2
        RouteUi.Kind.SPEAKER -> 3
    }

    private fun route(device: AudioDeviceInfo): RouteUi = kind(device).let { kind ->
        val name = when (kind) {
            RouteUi.Kind.PHONE -> context.getString(R.string.route_phone)
            RouteUi.Kind.SPEAKER -> context.getString(R.string.loudspeaker)
            RouteUi.Kind.HEADSET -> context.getString(R.string.route_headset)
            RouteUi.Kind.BLUETOOTH -> device.productName.toString().ifBlank { "Bluetooth" }
        }
        RouteUi(device.id, kind, name)
    }

    private fun look() {
        if (!on) return
        val chosen = audio.communicationDevice?.let(::route)
        now.value = Routes(devices().map(::route).sortedBy { it.kind }, chosen)
        hold(chosen?.kind == RouteUi.Kind.PHONE)
    }

    private fun hold(atEar: Boolean) {
        val lock = ear ?: return
        if (atEar && !lock.isHeld) lock.acquire(LONGEST)
        else if (!atEar && lock.isHeld) lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }

    private companion object {
        const val VOLUME = 70
        const val LONGEST = 4 * 3_600_000L
    }
}
