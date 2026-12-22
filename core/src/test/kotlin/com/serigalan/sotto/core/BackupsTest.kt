// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When backups are written, and that they are. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupsTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun words(at: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone).toString()
    private fun next(every: BackupEvery, last: String, failed: String? = null) = nextBackup(every, at(last), failed?.let(::at), zone)?.let(::words)

    @Test fun aBackupIsWrittenTheNightItIsDue() {
        // Written at night, the next one comes at the same time of night.
        assertEquals("2026-12-23T02:30", next(BackupEvery.DAY, "2026-12-22T03:30"))
        assertEquals("2026-12-29T02:30", next(BackupEvery.WEEK, "2026-12-22T03:30"))
        // In the evening, the night after the day has passed.
        assertEquals("2026-12-24T02:00", next(BackupEvery.DAY, "2026-12-22T22:00"))
        // By hand at noon the night would be too late: six hours over the day at most.
        assertEquals("2026-12-23T18:00", next(BackupEvery.DAY, "2026-12-22T12:00"))
        assertEquals("2026-12-23T02:00", next(BackupEvery.DAY, "2026-12-22T01:30"))
    }

    @Test fun afterAFailureItIsTriedAgainSixHoursLater() {
        assertEquals("2026-12-23T09:00", next(BackupEvery.DAY, "2026-12-22T03:30", failed = "2026-12-23T03:00"))
        // A failure long ago does not hold the next one back.
        assertEquals("2026-12-29T02:30", next(BackupEvery.WEEK, "2026-12-22T03:30", failed = "2026-12-22T01:00"))
    }

    @Test fun theFirstOneIsDueAtOnceAndNoneWithoutASchedule() {
        assertTrue(nextBackup(BackupEvery.DAY, 0, null, zone)!! < at("2026-12-22T12:00"))
        assertNull(nextBackup(BackupEvery.BY_HAND, 0, null, zone))
    }

    private class Written(val place: BackupPlace, val at: Long)

    private inner class Phone(private val test: TestScope) {
        val written = ArrayList<Written>()
        var result: BackupResult = BackupResult.Done(1234)
        val online = MutableStateFlow(true)
        val metered = MutableStateFlow(false)
        private val start = at("2026-12-22T12:00")
        private val thread = StandardTestDispatcher(test.testScheduler)
        val store = Store(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { SottoDb.Schema.create(it) }, thread, thread).also { it.db[Account.DEVICE] = MAIN_DEVICE }
        private val clock = Clock { start + test.currentTime }
        private val power = object : Power {
            override fun moment() = Unit
            override val inUse = false
            override suspend fun <T> awake(block: suspend () -> T): T = block()
            override suspend fun sleep(millis: Long) = delay(millis)
        }
        private val local = object : FolderBackups {
            override suspend fun write(folder: Folder, keep: Int): BackupResult = result.also { written += Written(BackupPlace.FOLDER, clock.now()) }
            override suspend fun find(folder: Folder) = emptyList<FoundBackup>()
            override suspend fun read(backup: FoundBackup, key: String?, step: (RestoreStep) -> Unit) = RestoreResult.Not.FAILED
        }
        var needed = 0
        private val cloud = object : CloudBackups {
            override suspend fun write(): BackupResult = result.also { written += Written(BackupPlace.CLOUD, clock.now()) }
            override suspend fun stillNeeded() { needed++ }
            override suspend fun delete(): BackupTrouble? = (result as? BackupResult.Not)?.why
            override suspend fun read(step: (RestoreStep) -> Unit) = RestoreResult.Not.FAILED
        }
        private val folder = object : Folder {
            override val name = "x"
            override fun list() = emptyList<Folder.Entry>()
            override fun open(entry: Folder.Entry) = this
            override fun read(entry: Folder.Entry) = throw java.io.IOException()
            override fun write(name: String) = throw java.io.IOException()
            override fun make(name: String) = this
            override fun rename(entry: Folder.Entry, name: String) = Unit
            override fun delete(entry: Folder.Entry) = Unit
        }
        val backups = Backups(store, clock, power, local, cloud, online, metered, { folder.takeIf { _ -> it == "there" } }) { zone }

        fun run() = also { test.backgroundScope.launch { backups.run() } }
        fun times() = written.map { words(it.at).take(16) }
        suspend fun plan(place: BackupPlace) = backups.plan(place).first()
    }

    @Test fun backupsAreWrittenByThemselves() = runTest {
        val phone = Phone(this).run()
        delay(3 * DAY)
        assertTrue(phone.written.isEmpty())
        // Choosing a folder turns them on, and the first one does not wait.
        phone.backups.setFolder("there")
        phone.backups.setEvery(BackupPlace.FOLDER, BackupEvery.DAY)
        delay(3 * DAY)
        assertEquals(listOf("2026-12-25T12:01", "2026-12-26T18:01", "2026-12-28T00:01"), phone.times())
        assertEquals(1234L, phone.plan(BackupPlace.FOLDER).size)
        // What does not work is said, and tried again later on.
        phone.result = BackupResult.Not(BackupTrouble.FAILED)
        delay(DAY)
        assertEquals(listOf("2026-12-29T02:00", "2026-12-29T08:00"), phone.times().drop(3))
        assertEquals(BackupTrouble.FAILED, phone.plan(BackupPlace.FOLDER).trouble)
        phone.result = BackupResult.Done(1)
        delay(DAY / 3)
        assertNull(phone.plan(BackupPlace.FOLDER).trouble)
        phone.backups.setOn(BackupPlace.FOLDER, false)
        val before = phone.written.size
        delay(10 * DAY)
        assertEquals(before, phone.written.size)
        assertEquals("there", phone.plan(BackupPlace.FOLDER).folder)
    }

    @Test fun aFolderThatIsGoneIsNamed() = runTest {
        val phone = Phone(this)
        assertEquals(BackupTrouble.NO_FOLDER, phone.backups.write(BackupPlace.FOLDER))
        phone.backups.setFolder("nowhere")
        assertEquals(BackupTrouble.NO_FOLDER, phone.backups.write(BackupPlace.FOLDER))
        assertTrue(phone.written.isEmpty())
        // Another folder is another chance.
        phone.backups.setFolder("there")
        assertNull(phone.plan(BackupPlace.FOLDER).trouble)
        assertNull(phone.backups.write(BackupPlace.FOLDER))
    }

    @Test fun theOneWithSignalWaitsForWifiButNotForever() = runTest {
        val phone = Phone(this)
        phone.metered.value = true
        phone.backups.setOn(BackupPlace.CLOUD, true)
        phone.run()
        // The very first one goes out right away.
        delay(3_600_000)
        assertEquals(1, phone.written.size)
        delay(6 * DAY)
        assertEquals(1, phone.written.size)
        phone.metered.value = false
        delay(60_000)
        assertEquals(2, phone.written.size)
        phone.metered.value = true
        delay(9 * DAY)
        assertEquals(3, phone.written.size)
        // Without a connection it waits for one.
        phone.online.value = false
        phone.metered.value = false
        delay(3 * DAY)
        assertEquals(3, phone.written.size)
        phone.online.value = true
        delay(120_000)
        assertEquals(4, phone.written.size)
        assertTrue(phone.needed > 2)
        phone.result = BackupResult.Not(BackupTrouble.OFFLINE)
        assertEquals(BackupTrouble.OFFLINE, phone.backups.deleteCloud())
        assertTrue(phone.plan(BackupPlace.CLOUD).on)
        // Only the main device has one.
        phone.store.write { this[Account.DEVICE] = 2 }
        assertTrue(!phone.plan(BackupPlace.CLOUD).on)
        phone.store.write { this[Account.DEVICE] = MAIN_DEVICE }
        phone.result = BackupResult.Done(1)
        assertNull(phone.backups.deleteCloud())
        assertEquals(BackupPlan(on = false, BackupEvery.DAY, null, 2, 0, 0, null, null), phone.plan(BackupPlace.CLOUD))
    }

    private companion object {
        const val DAY = 24 * 3_600_000L
    }
}
