// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import com.serigalan.sotto.store.Table
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Where a backup goes: into a folder on the phone, or encrypted to Signal. */
enum class BackupPlace { FOLDER, CLOUD }

/** How often a backup is written by itself. */
enum class BackupEvery(internal val millis: Long) { DAY(24 * HOUR), WEEK(7 * 24 * HOUR), BY_HAND(0) }

private const val HOUR = 3_600_000L

/** Why a backup could not be written. */
enum class BackupTrouble {
    /** The folder is gone, or may not be used any more. */
    NO_FOLDER,

    /** The recovery key of the account is not known here. */
    NO_KEY,
    OFFLINE,

    /** Signal does not take more of this account just now. */
    TOO_OFTEN,
    TOO_LARGE,
    FAILED,
}

/** What the user chose for one kind of backups, and how the last one went. */
data class BackupPlan(
    val on: Boolean,
    val every: BackupEvery,
    /** Only for the ones on the phone: the folder as Android names it, and how many are kept there. */
    val folder: String?,
    val keep: Int,
    /** When the last one was written, 0 for never, and how many bytes it had. */
    val lastAt: Long,
    val size: Long,
    val trouble: BackupTrouble?,
    /** From when on the next one is written by itself; null when none is. */
    val next: Long?,
)

/** Writes a history into a folder, and reads it from there. */
interface FolderBackups {
    /** Writes one more, keeps the last [keep] of those written here, and says how many bytes it had. */
    suspend fun write(folder: Folder, keep: Int): BackupResult

    /** Those that are there, the latest first. */
    suspend fun find(folder: Folder): List<FoundBackup>

    /** Reads one. Without a [key], that of the account is tried. */
    suspend fun read(backup: FoundBackup, key: String?, step: (RestoreStep) -> Unit): RestoreResult
}

/** The one backup an account can have with Signal. */
interface CloudBackups {
    suspend fun write(): BackupResult

    /** Signal removes what nobody asked for in a long time. */
    suspend fun stillNeeded()
    suspend fun delete(): BackupTrouble?
    suspend fun read(step: (RestoreStep) -> Unit): RestoreResult
}

sealed interface BackupResult {
    data class Done(val bytes: Long) : BackupResult
    data class Not(val why: BackupTrouble) : BackupResult
}

class FoundBackup(val at: Long, /** The folder it lies in, and the one with the files of all backups. */ val folder: Folder, val files: Folder?)

/** How far reading a backup is. */
sealed interface RestoreStep {
    data class Loading(val percent: Int) : RestoreStep
    data class Messages(val count: Int) : RestoreStep
    data class Files(val done: Int, val all: Int) : RestoreStep
}

sealed interface RestoreResult {
    /** How many messages and files were not here before. */
    data class Done(val messages: Int, val files: Int) : RestoreResult

    enum class Not : RestoreResult {
        NONE_THERE, NO_KEY, WRONG_KEY, OTHER_ACCOUNT, DAMAGED,

        /** Written by a version that came later. */
        TOO_NEW,
        OFFLINE, FAILED,
    }
}

/** Where the plan for one kind of backups is kept. It is about the account, and goes with it. */
private class PlanKeys(place: BackupPlace) {
    private val family = "backup.${place.name.lowercase()}"
    val on = Key.flag("$family.on")
    val every = Key("$family.every", BackupEvery::valueOf, BackupEvery::name)
    val folder = Key.text("$family.folder")
    val keep = Key.number("$family.keep")
    val lastAt = Key.number("$family.at")
    val size = Key.number("$family.size")
    val triedAt = Key.number("$family.tried")
    val trouble = Key("$family.trouble", BackupTrouble::valueOf, BackupTrouble::name)
}

private val KEYS = BackupPlace.entries.associateWith(::PlanKeys)

/**
 * From when on the next backup is written by itself: at night, once [every] is nearly over since the last one at
 * [lastAt], or six hours late at the latest. After one failed at [failedAt] it is tried again six hours later.
 */
internal fun nextBackup(every: BackupEvery, lastAt: Long, failedAt: Long?, zone: ZoneId): Long? {
    if (every == BackupEvery.BY_HAND) return null
    val from = Instant.ofEpochMilli(lastAt + every.millis - HOUR).atZone(zone)
    val night = when {
        from.hour in NIGHT -> from
        from.hour < NIGHT.first -> from.truncatedTo(ChronoUnit.DAYS).withHour(NIGHT.first)
        else -> from.truncatedTo(ChronoUnit.DAYS).plusDays(1).withHour(NIGHT.first)
    }
    val at = minOf(night.toInstant().toEpochMilli(), lastAt + every.millis + 6 * HOUR)
    return if (failedAt == null) at else maxOf(at, failedAt + 6 * HOUR)
}

private val NIGHT = 2..5

fun SottoDb.backupPlan(place: BackupPlace, zone: ZoneId): BackupPlan {
    val keys = KEYS.getValue(place)
    val folder = this[keys.folder]
    // A phone that was the main device once may be linked again as another one.
    val on = this[keys.on] == true && (if (place == BackupPlace.CLOUD) isMain else folder != null)
    val every = this[keys.every] ?: if (place == BackupPlace.CLOUD) BackupEvery.DAY else BackupEvery.WEEK
    val lastAt = this[keys.lastAt] ?: 0
    val trouble = this[keys.trouble]
    return BackupPlan(
        on, every, folder, (this[keys.keep] ?: 2).toInt(), lastAt, this[keys.size] ?: 0, trouble,
        next = if (on) nextBackup(every, lastAt, this[keys.triedAt].takeIf { trouble != null }, zone) else null,
    )
}

/** Writes backups when it is time to, and whenever the user wants one. */
class Backups(
    private val store: Store,
    private val clock: Clock,
    private val power: Power,
    private val local: FolderBackups,
    private val cloud: CloudBackups,
    private val online: StateFlow<Boolean>,
    /** Whether sending much costs money right now. */
    private val metered: StateFlow<Boolean>,
    /** Finds a folder again by the name Android gave it; null when it may not be used any more. */
    private val folder: (String) -> Folder?,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val one = Mutex()
    private val busy = MutableStateFlow<BackupPlace?>(null)

    /** What is being written right now. */
    val writing: StateFlow<BackupPlace?> = busy

    fun plan(place: BackupPlace): Flow<BackupPlan> = store.live(Table.SETTING) { backupPlan(place, zone()) }

    /** Runs until it is cancelled. */
    suspend fun run(): Unit = coroutineScope {
        for (place in BackupPlace.entries) launch {
            plan(place).collectLatest { plan ->
                val next = plan.next ?: return@collectLatest
                // Not in the very moment in which the app starts and everything else wants to be done, too.
                power.sleep(maxOf(next - clock.now(), A_WHILE))
                if (place == BackupPlace.CLOUD) awaitNetwork(plan)
                // It writes down how it went, and that must not end it.
                this@coroutineScope.launch { write(place) }
            }
        }
        launch {
            while (true) {
                power.sleep(SELDOM)
                online.first { it }
                if (store.read { backupPlan(BackupPlace.CLOUD, zone()) }.on) one.withLock { cloud.stillNeeded() }
            }
        }
    }

    /** Waits for a network that costs nothing, but not for good. */
    private suspend fun awaitNetwork(plan: BackupPlan) {
        val left = plan.lastAt + plan.every.millis + WAIT_FOR_WIFI - clock.now()
        if (metered.value && left > 0) withTimeoutOrNull(left) { metered.first { !it } }
        online.first { it }
    }

    /** Writes a backup now. Null when it worked. */
    suspend fun write(place: BackupPlace): BackupTrouble? = one.withLock {
        busy.value = place
        val at = clock.now()
        val result = try {
            when (place) {
                BackupPlace.CLOUD -> cloud.write()
                BackupPlace.FOLDER -> {
                    val plan = store.read { backupPlan(place, zone()) }
                    plan.folder?.let(folder)?.let { local.write(it, plan.keep) } ?: BackupResult.Not(BackupTrouble.NO_FOLDER)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            BackupResult.Not(BackupTrouble.FAILED)
        } finally {
            busy.value = null
        }
        val keys = KEYS.getValue(place)
        store.write {
            this[keys.triedAt] = at
            this[keys.trouble] = (result as? BackupResult.Not)?.why
            if (result is BackupResult.Done) {
                this[keys.lastAt] = at
                this[keys.size] = result.bytes
            }
        }
        (result as? BackupResult.Not)?.why
    }

    /** From now on backups go into this folder. Turns them on if they were not. */
    suspend fun setFolder(uri: String) = store.write {
        val keys = KEYS.getValue(BackupPlace.FOLDER)
        this[keys.folder] = uri
        this[keys.trouble] = null
        this[keys.on] = true
    }

    /** Turns the backups on or off; what was written so far stays. For those with Signal see [deleteCloud]. */
    suspend fun setOn(place: BackupPlace, on: Boolean) = store.write { this[KEYS.getValue(place).on] = on }

    suspend fun setEvery(place: BackupPlace, every: BackupEvery) = store.write { this[KEYS.getValue(place).every] = every }

    suspend fun setKeep(count: Int) = store.write { this[KEYS.getValue(BackupPlace.FOLDER).keep] = count.toLong() }

    /** Removes the backup from Signal and writes no more there. When that does not work, everything stays as it was. */
    suspend fun deleteCloud(): BackupTrouble? = one.withLock {
        busy.value = BackupPlace.CLOUD
        try {
            cloud.delete()?.let { return@withLock it }
        } finally {
            busy.value = null
        }
        val keys = KEYS.getValue(BackupPlace.CLOUD)
        store.write {
            this[keys.on] = null
            this[keys.lastAt] = null
            this[keys.size] = null
            this[keys.triedAt] = null
            this[keys.trouble] = null
        }
        null
    }

    private companion object {
        const val A_WHILE = 60_000L
        const val WAIT_FOR_WIFI = 7 * 24 * HOUR
        const val SELDOM = 3 * 24 * HOUR
    }
}
