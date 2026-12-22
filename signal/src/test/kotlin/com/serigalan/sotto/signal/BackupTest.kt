// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.BackupResult
import com.serigalan.sotto.core.BackupTrouble
import com.serigalan.sotto.core.Folder
import com.serigalan.sotto.core.FoundBackup
import com.serigalan.sotto.core.RestoreResult
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.AttachmentState
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.signal.libsignal.messagebackup.AccountEntropyPool

/** Writes backups into a folder and reads them on another phone of the account. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupTest {
    @get:Rule val temporary = TemporaryFolder()
    private val pool = AccountEntropyPool.generate()

    /** On another thread the clock of a test would run ahead in the meantime. */
    private val here = EmptyCoroutineContext

    private fun backups(phone: TestPhone) =
        LocalBackups(Archiver(phone.store, phone.power, "Sotto test", here), Restorer(phone.store, phone.clock, phone.power), phone.store, phone.media, phone.clock, phone.power, temporary.newFolder(), here)

    private suspend fun TestScope.full(server: FakeSignal): TestPhone = TestPhone.account(this, server).also { phone ->
        phone.store.write {
            this[Account.POOL] = pool
            FullPhone(this, phone.media, phone.clock.now()).fill()
        }
    }

    private suspend fun TestScope.other(server: FakeSignal, of: TestPhone) = TestPhone.device(this, server, of, 2).also { it.store.write { this[Account.POOL] = pool } }

    private suspend fun written(phone: TestPhone, into: File, keep: Int = 2) = assertTrue(backups(phone).write(FileFolder(into), keep) is BackupResult.Done)
    private fun names(folder: File): List<String> = folder.list()!!.sorted()

    @Test fun aBackupBringsEverythingBack() = runTest {
        val server = FakeSignal { TestPhone.START + currentTime }
        val phone = full(server)
        val chosen = temporary.newFolder("Documents")
        written(phone, chosen)
        val main = File(chosen, "SignalBackups")
        assertEquals(listOf(".nomedia", "files", "signal-backup-2026-05-28-20-26-40"), names(main))
        assertEquals(listOf("files", "main", "metadata", "sotto"), names(File(main, "signal-backup-2026-05-28-20-26-40")))
        val files = File(main, "files").walk().filter { it.isFile }.toList()
        assertEquals(2, files.size)
        assertTrue(files.all { it.name.length == 64 && it.parentFile!!.name == it.name.take(2) })

        val other = other(server, phone)
        val reader = backups(other)
        val found = reader.find(FileFolder(chosen)).single()
        assertEquals(TestPhone.START / 1000, found.at / 1000)
        val done = reader.read(found, null) {} as RestoreResult.Done
        assertEquals(2, done.files)
        // What is gone within a day is not kept.
        phone.store.write { messageQueries.allInOrder().executeAsList().map { messageQueries.byId(it).executeAsOne() }.single { it.body == "Gleich weg" }.let { messageQueries.drop(it.id) } }
        assertEquals(phone.store.read { FullPhone.picture(this) }, other.store.read { FullPhone.picture(this) })
        // The files are there as they were.
        suspend fun contents(of: TestPhone) = of.store.read { attachmentQueries.files().executeAsList() }.filterNotNull().size to
            of.store.read { messageQueries.allInOrder().executeAsList().flatMap { attachmentQueries.of(it).executeAsList() }.filter { it.state == AttachmentState.HERE } }.map { of.media.open(it.file_!!, it.file_key!!, it.size).use { from -> from.readBytes().toList() } }
        assertEquals(contents(phone), contents(other))
        // And once more nothing is added. The folder that was chosen may be the one with the backups itself.
        assertEquals(RestoreResult.Done(0, 0), reader.read(reader.find(FileFolder(main)).single(), pool.uppercase().chunked(4).joinToString(" ")) {})
    }

    @Test fun filesThatGotLostComeBack() = runTest {
        val server = FakeSignal { TestPhone.START + currentTime }
        val phone = full(server)
        val chosen = temporary.newFolder()
        written(phone, chosen)
        val lost = phone.store.read { messageQueries.allInOrder().executeAsList().flatMap { attachmentQueries.of(it).executeAsList() }.filter { it.state == AttachmentState.HERE } }
        phone.store.write { lost.forEach { attachmentQueries.goneIn(it.message) } }
        val backups = backups(phone)
        assertEquals(RestoreResult.Done(0, 2), backups.read(backups.find(FileFolder(chosen)).single(), null) {})
        val back = phone.store.read { lost.map { attachmentQueries.byId(it.id).executeAsOne() } }
        for ((before, now) in lost.zip(back)) assertArrayEquals(before.file_hash, now.file_hash)
        assertTrue(back.all { it.state == AttachmentState.HERE })
    }

    @Test fun onlySoManyAreKeptAndThoseOfOthersAlways() = runTest {
        val server = FakeSignal { TestPhone.START + currentTime }
        val phone = full(server)
        val chosen = temporary.newFolder("SignalBackups")
        written(phone, chosen)
        // As if Signal itself had written the first one, and had a file of its own.
        val first = names(chosen).last()
        File(chosen, "$first/sotto").delete()
        File(chosen, "signal-backup-2026-05-28-21-00-00-tmp").mkdir()
        val photo = phone.store.read { attachmentQueries.files().executeAsList().first()!! }
        repeat(4) { round ->
            delay(1_000)
            if (round == 1) phone.store.write { attachmentQueries.goneIn(messageQueries.allInOrder().executeAsList().first { attachmentQueries.of(it).executeAsList().any { file -> file.file_ == photo } }) }
            written(phone, chosen, keep = 2)
        }
        val left = names(chosen).filter { it.startsWith("signal-backup") }
        assertEquals(3, left.size)
        assertEquals(first, left.first())
        // Its files are still needed by the first.
        assertEquals(2, File(chosen, "files").walk().count { it.isFile })
        File(chosen, first).deleteRecursively()
        delay(1_000)
        written(phone, chosen, keep = 1)
        assertEquals(1, File(chosen, "files").walk().count { it.isFile })
    }

    @Test fun aWrongKeyAndAnotherAccountAreToldApart() = runTest {
        val server = FakeSignal { TestPhone.START + currentTime }
        val phone = full(server)
        val chosen = temporary.newFolder()
        written(phone, chosen)
        val other = other(server, phone)
        val reader = backups(other)
        suspend fun read(key: String?, found: FoundBackup? = null) = reader.read(found ?: reader.find(FileFolder(chosen)).first(), key) {}
        assertEquals(RestoreResult.Not.WRONG_KEY, read(AccountEntropyPool.generate()))
        assertEquals(RestoreResult.Not.NO_KEY, read("too short"))
        val stranger = TestPhone.account(this, server)
        val theirs = backups(stranger)
        assertEquals(RestoreResult.Not.OTHER_ACCOUNT, theirs.read(theirs.find(FileFolder(chosen)).single(), pool) {})
        assertEquals(RestoreResult.Not.NO_KEY, theirs.read(theirs.find(FileFolder(chosen)).single(), null) {})
        assertEquals(BackupResult.Not(BackupTrouble.NO_KEY), theirs.write(FileFolder(temporary.newFolder()), 2))
        assertEquals(emptyList<FoundBackup>(), theirs.find(FileFolder(temporary.newFolder())))
        assertEquals(BackupResult.Not(BackupTrouble.NO_FOLDER), backups(phone).write(FileFolder(File(chosen, "nowhere")), 2))
        val main = File(chosen, "SignalBackups").listFiles()!!.first { it.name.startsWith("signal-backup") }.let { File(it, "main") }
        main.writeBytes(main.readBytes().also { it[500] = (it[500] + 1).toByte() })
        assertEquals(RestoreResult.Not.DAMAGED, read(null))
    }

    /** A folder with no room left after so many bytes. */
    private class Full(private val folder: Folder, private val left: IntArray) : Folder by folder {
        override fun open(entry: Folder.Entry): Folder = Full(folder.open(entry), left)
        override fun make(name: String): Folder = Full(folder.make(name), left)
        override fun write(name: String) = object : java.io.FilterOutputStream(folder.write(name)) {
            override fun write(bytes: ByteArray, at: Int, length: Int) {
                left[0] -= length
                if (left[0] < 0) throw java.io.IOException("no room")
                out.write(bytes, at, length)
            }
        }
    }

    @Test fun whatDoesNotFitLeavesNothingBehind() = runTest {
        val phone = full(FakeSignal { TestPhone.START + currentTime })
        for (room in listOf(10, 3_000, 9_000, 12_000)) {
            val chosen = temporary.newFolder()
            val failed = runCatching { backups(phone).write(Full(FileFolder(chosen), intArrayOf(room)), 2) }
            assertTrue("with $room bytes", failed.isFailure)
            assertTrue(names(File(chosen, "SignalBackups")).none { it.startsWith("signal-backup") })
            written(phone, chosen)
            assertEquals(1, backups(phone).find(FileFolder(chosen)).size)
        }
    }
}
