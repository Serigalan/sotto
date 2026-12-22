// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.fetchRecentFiles
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.store.Store
import java.io.IOException
import org.signal.archive.proto.Frame

/** Reads a history into the database, wherever it came from. */
internal class Restorer(private val store: Store, private val clock: Clock, private val power: Power, /** Something was put on the list of the core. */ private val worked: () -> Unit = {}) {

    /** Reads a few entries at a time, so that what arrives in the meantime does not have to wait. Answers how many messages were new. */
    @Throws(IOException::class)
    suspend fun read(archive: ArchiveFile, read: (Int) -> Unit): Int = archive.open().use { frames ->
        val reader = store.read { FromArchive(this, clock.now()) }
        read(0)
        while (true) {
            val part = ArrayList<Frame>(AT_ONCE)
            while (part.size < AT_ONCE) part += frames.next() ?: break
            if (part.isEmpty()) break
            power.awake { store.write { part.forEach(reader::take) } }
            read(reader.added)
        }
        store.write {
            // What the account keeps is newer than any history.
            this[AccountStorage.VERSION] = null
            todo(Work.ReadStorage, clock.now(), once = true)
        }
        reader.added
    }

    /** To be called once whatever lies beside the history is here: the rest comes from Signal, if it still has it. */
    suspend fun fetchFiles() {
        store.write { fetchRecentFiles(clock.now()) }
        worked()
    }

    private companion object {
        const val AT_ONCE = 200
    }
}
