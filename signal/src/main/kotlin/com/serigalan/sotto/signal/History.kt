// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.HistoryStep
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.Outcome
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.store.Store
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.signal.archive.proto.Frame
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.protocol.ServiceId

/**
 * Takes over the messages of the main device after linking. It puts them into one encrypted file on Signal's servers,
 * and only this phone got the key for it. Every step can be interrupted and is gone on with later.
 */
internal class History(private val service: Service, private val files: Files, private val store: Store, private val clock: Clock, private val folder: File) {
    private val now = MutableStateFlow<HistoryStep?>(null)

    /** How far it is; null when there is nothing to take over. */
    val step: StateFlow<HistoryStep?> = now

    /** Where the file is, or why there is none. */
    @Serializable
    private class Place(val cdn: Int? = null, val key: String? = null, val error: String? = null)

    suspend fun run(): Outcome {
        val key = store.read { this[Account.HISTORY_KEY] } ?: return done()
        val aci = ServiceId.Aci.parseFromString(store.read { this[Account.ACI]!! })
        val place = store.read { this[PLACE] }?.let { JSON.decodeFromString(Place.serializer(), it) } ?: when (val asked = ask()) {
            is Reply.Ok -> asked.value
            is Reply.Later -> return Outcome.Rest(Work.ReadHistory, asked.millis ?: SOON)
            is Reply.No -> return done()
        }
        if (place.cdn == null || place.key == null) return done()
        val file = File(folder.apply { mkdirs() }, "history")
        val loaded = files.load(place.cdn, place.key, file, MOST) { have, all -> if (all > 0) show(HistoryStep.Loading((have * 100 / all).toInt())) }
        when (loaded) {
            is Reply.Later -> return Outcome.Rest(Work.ReadHistory, loaded.millis ?: SOON)
            is Reply.No -> return done()
            is Reply.Ok -> Unit
        }
        val backup = BackupKey(key.array)
        val archive = ArchiveFile(file, MessageBackupKey(backup, backup.deriveBackupId(aci)))
        if (!archive.isGenuine()) {
            // Loaded only in part, or damaged on the way: once more from the beginning.
            file.delete()
            return Outcome.Again()
        }
        return try {
            read(archive)
            done()
        } catch (_: IOException) {
            done()
        }
    }

    /** Asks where the file is. The server answers as soon as the main device is done, or after a minute that it is not. */
    private suspend fun ask(): Reply<Place> {
        show(HistoryStep.Waiting)
        val since = store.write { this[SINCE] ?: clock.now().also { this[SINCE] = it } }
        val reply = service.ask("GET", "/v1/devices/transfer_archive?timeout=$WAIT", timeout = (WAIT + 10) * 1000)
        return when {
            reply is Reply.Ok && reply.value.status == 200 -> {
                store.write { this[PLACE] = reply.value.text }
                Reply.Ok(JSON.decodeFromString(Place.serializer(), reply.value.text))
            }
            clock.now() - since > PATIENCE -> Reply.No(0, "the main device sent nothing")
            reply is Reply.No -> reply
            else -> Reply.Later((reply as? Reply.Later)?.millis)
        }
    }

    /** Reads a few entries at a time, so that what arrives in the meantime does not have to wait. */
    private suspend fun read(archive: ArchiveFile) = archive.open().use { frames ->
        val reader = store.read { FromArchive(this, clock.now()) }
        show(HistoryStep.Reading(0))
        while (true) {
            val part = ArrayList<Frame>(AT_ONCE)
            while (part.size < AT_ONCE) part += frames.next() ?: break
            if (part.isEmpty()) break
            store.write { part.forEach(reader::take) }
            show(HistoryStep.Reading(reader.added))
        }
    }

    private var shownAt = 0L

    /** Tells how far it is, but not so often that the display is redrawn all the time. */
    private fun show(step: HistoryStep) {
        val at = clock.now()
        if (step::class == now.value?.let { it::class } && at - shownAt < SELDOM) return
        shownAt = at
        now.value = step
    }

    private suspend fun done(): Outcome {
        File(folder, "history").delete()
        store.write {
            if (this[Account.HISTORY_KEY] != null) {
                this[Account.HISTORY_KEY] = null
                // What the account keeps is newer than any history.
                this[AccountStorage.VERSION] = null
                todo(Work.ReadStorage, clock.now(), once = true)
            }
            this[PLACE] = null
            this[SINCE] = null
        }
        now.value = null
        return Outcome.Done
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
        val PLACE = Key.text("signal.history.place")
        val SINCE = Key.number("signal.history.since")

        /** Seconds the server may take to answer. */
        const val WAIT = 60
        const val SOON = 2_000L
        const val SELDOM = 5_000L

        /** A main device with a long history needs its time. */
        const val PATIENCE = 60 * 60_000L
        const val AT_ONCE = 200
        const val MOST = 2L * 1024 * 1024 * 1024
    }
}
