// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.Uploads
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.store.Attachment
import com.serigalan.sotto.store.Store
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.whispersystems.signalservice.internal.push.AttachmentPointer

/** Loads the files of messages and puts them into the media folder, and brings ours to Signal. */
internal class Loader(
    private val service: Service, private val files: Files, private val media: MediaFiles, private val store: Store, private val clock: Clock, private val folder: File,
) : Uploads {

    suspend fun load(attachment: Long): Reply<Unit> {
        val row = store.read { attachmentQueries.byId(attachment).executeAsOneOrNull() } ?: return Reply.Ok(Unit)
        if (row.state == AttachmentState.HERE) return Reply.Ok(Unit)
        val pointer = row.remote?.let(AttachmentPointer.ADAPTER::decode) ?: return gone(row)
        val key = pointer.key?.toByteArray() ?: return gone(row)
        val place = pointer.cdnKey?.ifEmpty { null } ?: pointer.cdnId?.takeIf { it != 0L }?.toULong()?.toString() ?: return gone(row)
        if (row.size > MOST) return gone(row)
        store.write { attachmentQueries.setState(AttachmentState.LOADING, attachment) }
        val file = File(folder.apply { mkdirs() }, "file-$attachment")
        when (val loaded = files.load(pointer.cdnNumber ?: 0, place, file, MediaFiles.padded(row.size) + AROUND)) {
            is Reply.Later -> {
                store.write { attachmentQueries.setState(AttachmentState.OFFERED, attachment) }
                return loaded
            }
            is Reply.No -> {
                file.delete()
                return gone(row)
            }
            is Reply.Ok -> Unit
        }
        val kept = withContext(Dispatchers.IO) { media.take(file, key, row.size, pointer.digest?.toByteArray(), row.file_hash) }
        if (kept == null) {
            // Loaded in part only, or not what the sender announced.
            file.delete()
            return gone(row)
        }
        if (row.content_type == LONG_TEXT) return text(row, kept)
        store.write { attachmentQueries.setFile(kept.name, kept.key.array, kept.hash.array, kept.size, attachment) }
        return Reply.Ok(Unit)
    }

    private suspend fun gone(row: Attachment): Reply<Unit> {
        store.write { attachmentQueries.setState(AttachmentState.GONE, row.id) }
        return Reply.No(404)
    }

    /** A text that was too long for its message takes the place of the beginning that was there. */
    private suspend fun text(row: Attachment, kept: MediaFiles.Kept): Reply<Unit> {
        val whole = withContext(Dispatchers.IO) { media.open(kept.name, kept.key.array, kept.size).use { it.readBytes().decodeToString() } }
        store.write {
            messageQueries.setBody(whole, row.message)
            attachmentQueries.drop(row.id)
        }
        media.file(kept.name).delete()
        return Reply.Ok(Unit)
    }

    override suspend fun upload(attachment: Long): Bytes? {
        val row = store.read { attachmentQueries.byId(attachment).executeAsOneOrNull() } ?: return null
        val kept = MediaFiles.Kept(row.file_ ?: return null, Bytes(row.file_key!!), Bytes(row.file_hash!!), row.size)
        return bring(kept, row.content_type)?.copy(
            fileName = row.name, width = row.width?.toInt(), height = row.height?.toInt(),
            flags = if (row.kind == AttachmentKind.VOICE) AttachmentPointer.Flags.VOICE_MESSAGE.value else null, audioDurationSeconds = row.duration?.let { it / 1000f },
        )?.encode()?.let(::Bytes)
    }

    /** Brings a file from the media folder to Signal, encrypted as it is, and says where others find it and how they open it. */
    suspend fun bring(kept: MediaFiles.Kept, type: String): AttachmentPointer? {
        val file = media.file(kept.name).takeIf { it.exists() } ?: return null
        val place = bring(file) ?: return null
        val digest = withContext(Dispatchers.IO) {
            val sha = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { from ->
                val part = ByteArray(64 * 1024)
                while (true) sha.update(part, 0, from.read(part).takeIf { it >= 0 } ?: break)
            }
            Bytes(sha.digest())
        }
        return AttachmentPointer(
            cdnKey = place.key, cdnNumber = place.cdn, key = kept.key.wire(), digest = digest.wire(), size = kept.size.toInt(), contentType = type, uploadTimestamp = clock.now(),
        )
    }

    /** Brings any file to Signal; null when it did not get there. */
    suspend fun bring(file: File): UploadPlace? {
        val place = service.uploadPlace(file.length()).orNull() ?: return null
        return try {
            if (files.store(place, file) is Reply.Ok) place else null
        } catch (_: IOException) {
            null
        }
    }

    private companion object {
        /** As much as Signal's own apps take. */
        const val MOST = 150L * 1024 * 1024

        /** What encryption adds. */
        const val AROUND = 1024L
    }
}
