// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.io.OutputStream
import java.security.SecureRandom
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.signal.archive.proto.BackupInfo
import org.signal.archive.proto.Frame
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.messagebackup.OnlineBackupValidator
import org.signal.libsignal.messagebackup.ValidationError

/** Writes everything that is on the phone as one history. */
internal class Archiver(private val store: Store, private val power: Power, private val version: String, private val io: CoroutineContext = Dispatchers.IO) {

    /** What was written: [files] belong to it and lie in the media folder, each under the name it is to get beside the history. */
    class Written(val messages: Int, /** How many entries Signal's own library did not agree with. */ val refused: Int, val files: Map<String, String>)

    /**
     * Writes to [out] and closes it. Signal's library looks at every entry before it goes into the file: one that is
     * not as it should be is left out, since other apps would not take the whole file because of it.
     */
    @Throws(IOException::class)
    suspend fun write(out: OutputStream, key: MessageBackupKey, goal: ArchiveFor, now: Long): Written = withContext(io) {
        val info = BackupInfo(version = 1, backupTimeMs = now, mediaRootBackupKey = mediaKey().wire(), currentAppVersion = version, firstAppVersion = version).encode()
        var messages = 0
        var refused = 0
        lateinit var entries: ToArchive
        try {
            val check = OnlineBackupValidator(info, goal.check)
            ArchiveWriter(out, key, info).use { writer ->
                /** What is read at once is written at once, and the phone may only fall asleep in between. */
                suspend fun step(read: SottoDb.() -> Unit) = power.awake {
                    store.read(read)
                    for (frame in entries.taken()) {
                        // What is wrong may only be a detail, and with someone who is left out all they wrote would be missing as well.
                        val bytes = generateSequence(frame, ToArchive::simpler).map(Frame::encode).firstOrNull { bytes ->
                            try {
                                check.addFrame(bytes)
                                true
                            } catch (e: ValidationError) {
                                if (frame.account != null) throw e
                                refused++
                                false
                            }
                        } ?: continue
                        writer.write(bytes, frame.chatItem != null)
                        if (frame.chatItem != null) messages++
                    }
                }
                store.read { entries = ToArchive(this, now, goal) }
                step { entries.begin() }
                for (part in store.read { personQueries.familiar().executeAsList() }.chunked(AT_ONCE)) step { part.forEach(entries::person) }
                for (group in store.read { grpQueries.all().executeAsList() }) step { entries.group(group) }
                step { callLinkQueries.links().executeAsList().forEach(entries::link) }
                step { chatQueries.all().executeAsList().forEach(entries::chat) }
                for (part in store.read { messageQueries.allInOrder().executeAsList() }.chunked(AT_ONCE)) step { entries.messages(part) }
            }
            check.close()
        } catch (e: ValidationError) {
            throw IOException("not a proper history: ${e.message}")
        }
        Written(messages, refused, entries.files)
    }

    /** The key of the media in Signal's cloud is part of every history, whether there are any or not. */
    private suspend fun mediaKey(): Bytes = store.read { this[Account.MEDIA_KEY] }
        ?: store.write { this[Account.MEDIA_KEY] ?: Bytes(ByteArray(32).also(SecureRandom()::nextBytes)).also { this[Account.MEDIA_KEY] = it } }

    private companion object {
        const val AT_ONCE = 100
    }
}
