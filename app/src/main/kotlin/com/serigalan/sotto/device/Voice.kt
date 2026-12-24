// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.serigalan.sotto.ui.R
import java.io.FileDescriptor
import java.io.FileInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sound that lies in memory, since on the disk it is encrypted. */
private class Sound(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize(): Long = bytes.size.toLong()
    override fun close() = Unit
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= bytes.size) return -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
}

/** How long a sound is, in milliseconds. */
fun lengthOf(sound: ByteArray): Long? = try {
    MediaMetadataRetriever().use { reader ->
        reader.setDataSource(Sound(sound))
        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    }
} catch (_: RuntimeException) {
    null
}

/** Plays one voice note at a time, and the next one after it. All of it happens on the main thread. */
class VoicePlayer(
    private val context: Context, private val scope: CoroutineScope,
    /** The speed that was chosen last, and where a new one is kept. */
    private val chosen: () -> Float, private val choose: (Float) -> Unit,
    /** Says why there is nothing to hear. */
    private val tell: (Int) -> Unit,
) {
    data class Playing(val file: Long, val at: Long, val length: Long, val speed: Float)

    private val now = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = now
    private var player: MediaPlayer? = null
    private var ticking: Job? = null

    private val audio = context.getSystemService(AudioManager::class.java)
    private val kind = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    /** Music pauses for a voice note, and a voice note ends when something else is to be heard, such as a call. */
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(kind)
        .setOnAudioFocusChangeListener({ if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop() }, Handler(Looper.getMainLooper()))
        .build()

    /** Plays [file], whose sound [load] brings. At its end [next] says what follows. */
    fun play(file: Long, load: suspend (Long) -> ByteArray?, next: suspend (Long) -> Long?) {
        end()
        ticking = scope.launch(Dispatchers.Main) {
            val speed = chosen()
            val new = withContext(Dispatchers.IO) { load(file) }?.let { started(it, speed) }
            if (new == null) {
                tell(R.string.cannot_play)
                return@launch stop()
            }
            player = new
            var over = false
            new.setOnCompletionListener { over = true }
            now.value = Playing(file, 0, new.duration.toLong(), speed)
            // The control panel of the Kompakt sets the volume of the ringtone only, so this one is easily overlooked.
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) tell(R.string.media_volume_zero)
            while (!over) {
                now.value = now.value?.copy(at = new.currentPosition.toLong())
                // Once a second is enough to see it move, and as much as e-ink should have to do.
                delay(if (new.duration - new.currentPosition < 1000) 150 else 1000)
            }
            val following = next(file)
            if (following != null) play(following, load, next) else stop()
        }
    }

    /** A player that is on its way with [sound]; null when it cannot be played. */
    private fun started(sound: ByteArray, speed: Float): MediaPlayer? {
        val new = MediaPlayer()
        return try {
            new.setAudioAttributes(kind)
            new.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            new.setDataSource(Sound(sound))
            new.prepare()
            audio.requestAudioFocus(focus)
            new.start()
            new.playbackParams = PlaybackParams().setSpeed(speed)
            new
        } catch (e: Exception) {
            Log.w("Voice", "cannot play", e)
            new.release()
            null
        }
    }

    fun stop() {
        end()
        audio.abandonAudioFocusRequest(focus)
    }

    /** Ends what plays now, without giving the sound away yet, since another voice note may follow. */
    private fun end() {
        val old = player
        player = null
        now.value = null
        if (old != null) {
            old.setOnCompletionListener(null)
            old.release()
        }
        ticking?.cancel()
        ticking = null
    }

    /** Once, one and a half times, twice as fast, and from the beginning. The speed holds for the next ones too. */
    fun faster() {
        val before = now.value ?: return
        val speed = when (before.speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        player?.playbackParams = PlaybackParams().setSpeed(speed)
        now.value = before.copy(speed = speed)
        choose(speed)
    }
}

/** Records a voice note. It only ever lies in memory until it is encrypted. */
class VoiceRecorder(private val context: Context) {
    class Note(val sound: ByteArray, val length: Long)

    private var recorder: MediaRecorder? = null
    private var file: FileDescriptor? = null
    private var since = 0L

    val length: Long get() = if (recorder == null) 0 else SystemClock.elapsedRealtime() - since

    /** False when the microphone is not to be had. */
    fun start(): Boolean {
        val memory = Os.memfd_create("voice", 0)
        val new = MediaRecorder(context)
        return try {
            new.setAudioSource(MediaRecorder.AudioSource.MIC)
            new.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            new.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            new.setAudioChannels(1)
            new.setAudioSamplingRate(44_100)
            new.setAudioEncodingBitRate(48_000)
            new.setOutputFile(memory)
            new.prepare()
            new.start()
            recorder = new
            file = memory
            since = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            Log.w("Voice", "cannot record", e)
            new.release()
            Os.close(memory)
            false
        }
    }

    /** Ends the recording. Null when it was too short to hold anything. */
    fun finish(): Note? {
        val old = recorder ?: return null
        val memory = file ?: return null
        val length = length
        recorder = null
        file = null
        return try {
            old.stop()
            Os.lseek(memory, 0, OsConstants.SEEK_SET)
            val sound = FileInputStream(memory).readBytes()
            if (length < SHORTEST || sound.isEmpty()) null else Note(sound, length)
        } catch (_: RuntimeException) {
            // Stopped before the first sound.
            null
        } finally {
            old.release()
            Os.close(memory)
        }
    }

    companion object {
        const val TYPE = "audio/mp4"
        private const val SHORTEST = 500L
    }
}
