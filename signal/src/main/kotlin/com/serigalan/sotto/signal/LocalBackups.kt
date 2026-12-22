// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.BackupResult
import com.serigalan.sotto.core.BackupTrouble
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Folder
import com.serigalan.sotto.core.FolderBackups
import com.serigalan.sotto.core.FoundBackup
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.RestoreResult
import com.serigalan.sotto.core.RestoreStep
import com.serigalan.sotto.core.get
import com.serigalan.sotto.store.BesideBackup
import com.serigalan.sotto.store.Store
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString
import okio.buffer
import okio.source
import org.signal.archive.local.proto.FilesFrame
import org.signal.archive.local.proto.Metadata
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.protocol.ServiceId

/**
 * Backups in a folder, laid out as Signal's own app for Android does it, so that each can read those of the other:
 *
 *     SignalBackups/
 *       signal-backup-2026-12-22-02-00-00/   one backup, named by its time in UTC
 *         metadata                           the encrypted name of the account it belongs to
 *         main                               the history
 *         files                              the names of the files it needs
 *       files/a7/a7…                         the files of all backups
 */
internal class LocalBackups(
    private val archiver: Archiver, private val restorer: Restorer, private val store: Store, private val media: MediaFiles, private val clock: Clock, private val power: Power, private val work: File,
    private val io: CoroutineContext = Dispatchers.IO,
) : FolderBackups {

    override suspend fun write(folder: Folder, keep: Int): BackupResult = withContext(io) {
        val pool = store.read { this[Account.POOL] }?.takeIf(AccountEntropyPool::isValid) ?: return@withContext BackupResult.Not(BackupTrouble.NO_KEY)
        val key = AccountEntropyPool.deriveBackupKey(pool)
        val id = key.deriveBackupId(ServiceId.Aci.parseFromString(store.read { this[Account.ACI]!! }))
        val all = try {
            main(folder) ?: folder.make(MAIN)
        } catch (_: IOException) {
            return@withContext BackupResult.Not(BackupTrouble.NO_FOLDER)
        }
        val now = clock.now()
        val name = PREFIX + STAMP.format(Instant.ofEpochMilli(now))
        try {
            // Without it the photos would turn up in every gallery, as files that cannot be opened.
            if (all.find(NO_MEDIA) == null) all.write(NO_MEDIA).close()
            // Left over from one that was broken off.
            for (entry in all.list()) if (entry.isFolder && entry.name.startsWith(PREFIX) && entry.name.endsWith(UNFINISHED)) all.delete(entry)
            val mine = all.make(name + UNFINISHED)
            mine.write("metadata").use { it.write(metadata(key, id).encode()) }
            var bytes = 0L
            val written = archiver.write(Counted(mine.write("main").buffered()) { bytes += it }, MessageBackupKey(key, id), ArchiveFor.FOLDER, now)
            val shelf = all.folder(FILES)
            val kept = carry(written.files, shelf)
            mine.write(FILES).buffered().use { out -> for (file in kept) FilesFrame(mediaName = file).encode().let { frame -> out.write(size(frame.size)); out.write(frame) } }
            mine.write(OURS).close()
            all.rename(all.find(name + UNFINISHED) ?: throw IOException("lost"), name)
            try {
                tidy(all, shelf, keep)
            } catch (_: IOException) {
                // It is written, and that counts. The next one tidies up.
            }
            BackupResult.Done(bytes)
        } catch (e: IOException) {
            try {
                all.find(name + UNFINISHED)?.let(all::delete)
            } catch (_: IOException) {
                // The next one clears it away.
            }
            throw e
        }
    }

    /** Copies the files that are not there yet, encrypted as they are, and answers the names of all that are there then. */
    private suspend fun carry(files: Map<String, String>, shelf: Folder): Set<String> {
        val shelves = shelf.list().filter { it.isFolder }.associateTo(HashMap()) { it.name to shelf.open(it) }
        val there = shelves.values.flatMap { it.list() }.associate { it.name to it.size }
        val kept = LinkedHashSet<String>()
        for ((name, own) in files) power.awake {
            val from = media.file(own)
            if (there[name] == from.length()) kept += name
            else if (from.exists()) {
                val into = shelves.getOrPut(name.take(2)) { shelf.make(name.take(2)) }
                // Half a file from the last time makes way.
                if (name in there) into.find(name)?.let(into::delete)
                try {
                    into.write(name).use { out -> from.inputStream().use { it.copyTo(out, PART) } }
                } catch (e: IOException) {
                    into.find(name)?.let(into::delete)
                    throw e
                }
                kept += name
            }
        }
        return kept
    }

    /** Removes the oldest of those written here, and then every file that no backup needs any more. */
    private fun tidy(all: Folder, shelf: Folder, keep: Int) {
        val backups = backups(all).map { (entry, _) -> entry to all.open(entry) }
        val old = backups.filter { (_, inside) -> inside.find(OURS) != null }.drop(keep.coerceAtLeast(1)).map { it.first.id }.toSet()
        for ((entry, _) in backups) if (entry.id in old) all.delete(entry)
        val needed = HashSet<String>()
        for ((entry, inside) in backups) if (entry.id !in old) needed += names(inside.read(inside.find(FILES) ?: return))
        for (part in shelf.list()) if (part.isFolder) shelf.open(part).let { some -> for (file in some.list()) if (!file.isFolder && file.name !in needed) some.delete(file) }
    }

    /** The finished ones in a folder with their times, the latest first. */
    private fun backups(all: Folder): List<Pair<Folder.Entry, Long>> = all.list().mapNotNull { entry -> if (entry.isFolder) timeOf(entry.name)?.let { entry to it } else null }.sortedByDescending { it.second }

    override suspend fun find(folder: Folder): List<FoundBackup> = withContext(io) {
        try {
            val all = main(folder) ?: return@withContext emptyList()
            val files = all.find(FILES)?.let(all::open)
            backups(all).map { (entry, at) -> FoundBackup(at, all.open(entry), files) }
        } catch (_: IOException) {
            emptyList()
        }
    }

    override suspend fun read(backup: FoundBackup, key: String?, step: (RestoreStep) -> Unit): RestoreResult = withContext(io) {
        val pool = (key?.filter(Char::isLetterOrDigit)?.lowercase() ?: store.read { this[Account.POOL] })?.takeIf(AccountEntropyPool::isValid) ?: return@withContext RestoreResult.Not.NO_KEY
        try {
            val entries = backup.folder.list().associateBy { it.name }
            val about = Metadata.ADAPTER.decode(backup.folder.read(entries["metadata"] ?: return@withContext RestoreResult.Not.DAMAGED).use { it.readBytes() })
            val main = entries["main"] ?: return@withContext RestoreResult.Not.DAMAGED
            if (about.version > VERSION) return@withContext RestoreResult.Not.TOO_NEW
            val root = AccountEntropyPool.deriveBackupKey(pool)
            val id = about.backupId?.let { change(it.encryptedId.toByteArray(), root, it.iv.toByteArray()) }?.takeIf { it.size == ID } ?: return@withContext RestoreResult.Not.DAMAGED
            val expected = root.deriveBackupId(ServiceId.Aci.parseFromString(store.read { this[Account.ACI]!! }))
            val archive = ArchiveFile(main.size, { backup.folder.read(main) }, MessageBackupKey(root, id))
            // Another key makes another name out of what stands there; whether it fits shows in the file itself.
            if (!power.awake { archive.isGenuine() }) return@withContext if (id.contentEquals(expected)) RestoreResult.Not.DAMAGED else RestoreResult.Not.WRONG_KEY
            if (!id.contentEquals(expected)) return@withContext RestoreResult.Not.OTHER_ACCOUNT
            val messages = restorer.read(archive) { step(RestoreStep.Messages(it)) }
            val files = backup.files?.let { fetch(it, step) } ?: 0
            restorer.fetchFiles()
            RestoreResult.Done(messages, files)
        } catch (_: IOException) {
            RestoreResult.Not.DAMAGED
        } finally {
            store.write { attachmentQueries.forgetLocal() }
        }
    }

    /** Fetches the files of messages that are not here, and answers how many there were. */
    private suspend fun fetch(shelf: Folder, step: (RestoreStep) -> Unit): Int {
        val wanted = store.read { attachmentQueries.besideBackup().executeAsList() }
        if (wanted.isEmpty()) return 0
        val shelves = shelf.list().filter { it.isFolder }.associate { it.name to shelf.open(it) }
        val listed = HashMap<String, Map<String, Folder.Entry>>()
        var fetched = 0
        work.mkdirs()
        wanted.forEachIndexed { i, row ->
            step(RestoreStep.Files(i, wanted.size))
            val name = ArchiveMessages.localName(row.file_hash!!, row.file_key!!)
            val folder = shelves[name.take(2)] ?: return@forEachIndexed
            val entry = listed.getOrPut(folder.name) { folder.list().associateBy { it.name } }[name] ?: return@forEachIndexed
            if (power.awake { fetch(row, folder, entry) }) fetched++
        }
        return fetched
    }

    private suspend fun fetch(row: BesideBackup, folder: Folder, entry: Folder.Entry): Boolean {
        val copy = File(work, "from-backup")
        try {
            folder.read(entry).use { from -> copy.outputStream().use { from.copyTo(it, PART) } }
            val kept = media.take(copy, row.file_key!!, row.size, null, row.file_hash) ?: return false
            store.write { attachmentQueries.setFile(kept.name, kept.key.array, kept.hash.array, kept.size, row.id) }
            return true
        } catch (_: IOException) {
            // One file less is no reason to give up on the others.
            return false
        } finally {
            copy.delete()
        }
    }

    /** The folder with the backups: the one that was chosen, or the one in it. */
    private fun main(folder: Folder): Folder? {
        val inside = folder.list()
        inside.find { it.isFolder && it.name == MAIN }?.let { return folder.open(it) }
        val isIt = inside.any { it.isFolder && timeOf(it.name) != null } || (folder.name == MAIN && inside.any { it.isFolder && it.name == FILES })
        return if (isIt || folder.name == MAIN) folder else null
    }

    private fun metadata(key: BackupKey, id: ByteArray): Metadata {
        val iv = ByteArray(IV).also(SecureRandom()::nextBytes)
        return Metadata(VERSION, Metadata.EncryptedBackupId(iv.toByteString(), change(id, key, iv).toByteString()))
    }

    /** Encrypts the name of an account in a backup, or decrypts it: with this cipher both are the same. */
    private fun change(id: ByteArray, key: BackupKey, iv: ByteArray): ByteArray {
        if (iv.size != IV) throw IOException("strange metadata")
        return Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.deriveLocalBackupMetadataKey(), "AES"), IvParameterSpec(iv.copyOf(16))) }.doFinal(id)
    }

    private fun names(list: InputStream): List<String> = list.source().buffer().use { from ->
        buildList { while (!from.exhausted()) FilesFrame.ADAPTER.decode(from.readByteArray(ArchiveFile.size(from).toLong())).mediaName?.let(::add) }
    }

    private class Counted(private val out: OutputStream, private val count: (Int) -> Unit) : OutputStream() {
        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)
        override fun write(bytes: ByteArray, at: Int, length: Int) {
            out.write(bytes, at, length)
            count(length)
        }

        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    companion object {
        private const val VERSION = 1
        private const val IV = 12
        private const val ID = 16
        private const val PART = 64 * 1024
        private const val MAIN = "SignalBackups"
        private const val FILES = "files"
        private const val PREFIX = "signal-backup-"
        private const val UNFINISHED = "-tmp"
        private const val NO_MEDIA = ".nomedia"

        /** Lies in the backups written here. Those of others in the same folder are never removed. */
        private const val OURS = "sotto"
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss").withZone(ZoneOffset.UTC)

        private fun timeOf(name: String): Long? = if (!name.startsWith(PREFIX)) null else try {
            Instant.from(STAMP.parse(name.removePrefix(PREFIX))).toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }

        /** How long an entry is, as it stands before each. */
        fun size(count: Int): ByteArray = if (count < 128) byteArrayOf(count.toByte()) else byteArrayOf((count and 127 or 128).toByte()) + size(count ushr 7)
    }
}
