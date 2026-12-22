// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What can happen to the connection. The names are kept in the file, so they stay as they are. */
enum class Happened { STARTED, ONLINE, LOST, NETWORK, NO_NETWORK, LATE, SIGNED_OUT, OUTDATED, FAILED }

/**
 * Notes what happens to the connection, for when messages come late. It says nothing of people or messages, only when
 * something happened, and for [Happened.LATE] by how many seconds a message was late.
 */
class Journal(private val file: File, private val now: () -> Long) {
    data class Line(val at: Long, val what: Happened, val number: Long = 0)

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "journal") }
    private val kept = MutableStateFlow(read())

    /** The latest last. */
    val lines: StateFlow<List<Line>> = kept

    fun note(what: Happened, number: Long = 0) {
        val line = Line(now(), what, number)
        writer.execute {
            val all = kept.value + line
            try {
                if (all.size > MOST) {
                    kept.value = all.takeLast(MOST / 2)
                    file.writeText(kept.value.joinToString("") { written(it) })
                } else {
                    kept.value = all
                    file.appendText(written(line))
                }
            } catch (_: IOException) {
                // The disk is full; there are worse things then than a missing line.
            }
        }
    }

    private fun written(line: Line) = "${line.at} ${line.what} ${line.number}\n"

    private fun read(): List<Line> = try {
        file.readLines().mapNotNull { text ->
            val parts = text.split(' ')
            val what = Happened.entries.find { it.name == parts.getOrNull(1) } ?: return@mapNotNull null
            Line(parts[0].toLongOrNull() ?: return@mapNotNull null, what, parts.getOrNull(2)?.toLongOrNull() ?: 0)
        }
    } catch (_: IOException) {
        emptyList()
    }

    private companion object {
        const val MOST = 1000
    }
}
