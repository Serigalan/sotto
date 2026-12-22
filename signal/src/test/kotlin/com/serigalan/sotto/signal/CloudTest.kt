// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.BackupResult
import com.serigalan.sotto.core.BackupTrouble
import com.serigalan.sotto.core.RestoreResult
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.messagebackup.MessageBackup
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.protocol.ServiceId

/** The backup with Signal, kept by a server that checks every pass and a vault that gives out its secrets once. */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudTest {
    @get:Rule val temporary = TemporaryFolder()
    private val pool = AccountEntropyPool.generate()

    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }
    private fun cloud(phone: TestPhone, server: FakeSignal) = SignalCloud(
        phone.service, server.backups, Files(Http("test", OkHttpClient())) { server.files.address }, Archiver(phone.store, phone.power, "Sotto test", EmptyCoroutineContext),
        Restorer(phone.store, phone.clock, phone.power), phone.store, phone.clock, phone.power, temporary.newFolder(), server.backups.parameters,
    )

    private suspend fun knows(phone: TestPhone) = phone.store.write { this[Account.POOL] = pool }

    @Test fun aBackupIsWrittenAndReadOnAnotherDevice() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server)
        knows(phone)
        phone.store.write { FullPhone(this, phone.media, phone.clock.now()).fill() }
        val cloud = cloud(phone, server)
        assertEquals(RestoreResult.Not.NONE_THERE, cloud.read {})
        val done = cloud.write() as BackupResult.Done
        val (name, file) = server.files.kept.entries.single()
        assertEquals(file.size.toLong(), done.bytes)
        assertEquals("SBACKUP\u0001", file.substring(0, 8).utf8())
        // The second one takes up the chain of secrets where the first ended, and takes its place.
        assertTrue(cloud.write() is BackupResult.Done)
        assertNotEquals(file, server.files.kept.getValue(name))
        // One request in the own name is enough for a week.
        assertEquals(1, server.backups.passes)
        delay(8 * 86_400_000L)
        assertTrue(cloud.write() is BackupResult.Done)
        assertEquals(2, server.backups.passes)

        val other = TestPhone.device(this, server, phone, 2)
        knows(other)
        val steps = ArrayList<Any>()
        val read = cloud(other, server).read { steps += it } as RestoreResult.Done
        assertTrue(read.messages > 40)
        val before = phone.store.read { chatQueries.overview().executeAsList().map { it.title to it.active_at } }
        assertEquals(before, other.store.read { chatQueries.overview().executeAsList().map { it.title to it.active_at } })
    }

    @Test fun signalsOwnLibraryAgreesWithTheFile() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server)
        knows(phone)
        phone.store.write { FullPhone(this, phone.media, phone.clock.now()).fill() }
        cloud(phone, server).write()
        val file = server.files.kept.values.single()
        val note = 8 + 2 + 180
        val key = AccountEntropyPool.deriveBackupKey(pool)
        val token = server.backups.secrets.single()
        val inner = file.substring(note).toByteArray()
        MessageBackup.validate(MessageBackupKey(key, key.deriveBackupId(ServiceId.Aci.parseFromString(phone.aci)), token), MessageBackup.Purpose.REMOTE_BACKUP, { inner.inputStream() }, inner.size.toLong())
        assertEquals(180, file.substring(10, note).size)
        assertEquals(listOf(180 and 127 or 128, 180 shr 7).map(Int::toByte), file.substring(8, 10).toByteArray().toList())
        assertEquals(file, file.toByteArray().toByteString())
    }

    @Test fun troubleIsNamed() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server)
        val cloud = cloud(phone, server)
        assertEquals(BackupResult.Not(BackupTrouble.NO_KEY), cloud.write())
        knows(phone)
        server.backups.trouble = Reply.Later()
        assertEquals(BackupResult.Not(BackupTrouble.OFFLINE), cloud.write())
        server.backups.trouble = Reply.Later(60_000)
        assertEquals(BackupResult.Not(BackupTrouble.TOO_OFTEN), cloud.write())
        assertEquals(RestoreResult.Not.OFFLINE, cloud.read {})
        server.backups.trouble = null
        // Only the main device may begin with backups.
        val linked = TestPhone.device(this, server, phone, 2)
        knows(linked)
        assertEquals(BackupResult.Not(BackupTrouble.FAILED), cloud(linked, server).write())
        assertTrue(cloud.write() is BackupResult.Done)
        cloud.stillNeeded()
        assertEquals(1, server.backups.kept)
        assertNull(cloud.delete())
        assertTrue(server.files.kept.isEmpty())
        assertNull(cloud.delete())
        assertEquals(RestoreResult.Not.NONE_THERE, cloud.read {})
        assertTrue(cloud.write() is BackupResult.Done)
        // With another recovery key nothing is found.
        phone.store.write { this[Account.POOL] = AccountEntropyPool.generate() }
        assertEquals(RestoreResult.Not.NONE_THERE, cloud.read {})
    }

    @Test fun aNewMainDeviceTakesUpTheChain() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server)
        knows(phone)
        cloud(phone, server).write()
        val again = TestPhone.again(this, server, phone)
        knows(again)
        assertTrue(cloud(again, server).write() is BackupResult.Done)
    }
}
