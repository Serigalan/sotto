// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.AddStep
import com.serigalan.sotto.core.BackupResult
import com.serigalan.sotto.core.BackupTrouble
import com.serigalan.sotto.core.CloudBackups
import com.serigalan.sotto.core.Devices
import com.serigalan.sotto.core.Folder
import com.serigalan.sotto.core.FolderBackups
import com.serigalan.sotto.core.FoundBackup
import com.serigalan.sotto.core.MAIN_DEVICE
import com.serigalan.sotto.core.MainResult
import com.serigalan.sotto.core.OtherDevice
import com.serigalan.sotto.core.RestoreResult
import com.serigalan.sotto.core.RestoreStep
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.Store
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow

/** The devices of an account without a server that would know them. */
class TestDevices(private val store: Store) : Devices {
    val all = arrayListOf(OtherDevice(2, "Signal Desktop", 1_766_200_000_000), OtherDevice(4, null, 1_764_600_000_000))
    var answer = MainResult.DONE

    override suspend fun becomeMain(code: Int?): MainResult {
        if (answer == MainResult.NEEDS_CODE && code != null) return if (code == 123456) MainResult.DONE.also { store.write { this[Account.DEVICE] = MAIN_DEVICE } } else MainResult.WRONG_CODE
        if (answer == MainResult.DONE) store.write { this[Account.DEVICE] = MAIN_DEVICE }
        return answer
    }

    override suspend fun others(): List<OtherDevice> = all.toList()

    override fun add(url: String, history: Boolean) = flow {
        emit(AddStep.Linking)
        if (url.endsWith("old")) return@flow emit(AddStep.Failed.EXPIRED)
        all += OtherDevice(all.size + 4, if (url.endsWith("slow")) "Laptop" else "Tablet", 1_766_200_000_000)
        if (url.endsWith("slow")) {
            emit(AddStep.Copying(12, 340))
            awaitCancellation()
        }
        if (history) emit(AddStep.Copying())
        emit(AddStep.Done)
    }

    override suspend fun remove(device: Int): Boolean = all.removeIf { it.number == device }
}

/** Says what a test wants to hear about backups, and remembers what it was asked. */
class TestBackups : FolderBackups, CloudBackups {
    var found = emptyList<FoundBackup>()
    var result: BackupResult = BackupResult.Done(3_200_000)
    val asked = ArrayList<String>()
    var deletes: BackupTrouble? = null

    override suspend fun write(folder: Folder, keep: Int): BackupResult = result.also { asked += "write $keep into ${folder.name}" }
    override suspend fun find(folder: Folder) = found
    override suspend fun write(): BackupResult = result.also { asked += "write to the cloud" }
    override suspend fun stillNeeded() = Unit
    override suspend fun delete(): BackupTrouble? = deletes.also { asked += "delete" }

    override suspend fun read(backup: FoundBackup, key: String?, step: (RestoreStep) -> Unit): RestoreResult {
        step(RestoreStep.Messages(17))
        return when (key?.filter(Char::isLetterOrDigit)) {
            null -> RestoreResult.Not.WRONG_KEY
            "a".repeat(64) -> RestoreResult.Done(1234, 56)
            else -> RestoreResult.Not.WRONG_KEY
        }
    }

    override suspend fun read(step: (RestoreStep) -> Unit): RestoreResult = RestoreResult.Not.NONE_THERE
}
