// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.SottoDb

/** Milliseconds since 1970. */
fun interface Clock {
    fun now(): Long
}

/** Opens envelopes. Runs inside the transaction that also files what is in them. */
fun interface Opener {
    fun open(db: SottoDb, envelope: ByteArray, serverAt: Long): Opened
}

sealed interface Opened {
    class Read(val letter: Letter) : Opened

    /** Could not be opened. With an [error] its sender can be asked for it again. */
    class Unreadable(val from: Sender, val sentAt: Long, val group: String?, val error: Bytes?) : Opened

    /** Nothing to file: seen before, or nothing in it for us. */
    data object Skip : Opened
}

/** Hands messages to Signal. */
interface Post {
    suspend fun toPerson(aci: String, content: Content, sentAt: Long, how: How = How.NORMAL): Sent

    /** To many members of a group at once; says for each how it went. */
    suspend fun toGroup(group: GroupRef, acis: List<String>, content: Content, sentAt: Long, how: How = How.NORMAL): Map<String, Sent>

    suspend fun toOwnDevices(content: SyncContent, sentAt: Long): Sent

    /** Sends a kept message again to a device that could not open it. */
    suspend fun again(request: Unopened, from: Sender): Sent
}

/** [urgent] wakes the other phone; [onlineOnly] is dropped where nobody is connected. */
data class How(val urgent: Boolean = true, val onlineOnly: Boolean = false) {
    companion object {
        val NORMAL = How()
        val QUIET = How(urgent = false)
        val NOW_OR_NEVER = How(urgent = false, onlineOnly = true)
    }
}

/** How sending to someone went. */
sealed interface Sent {
    data class Done(val sealed: Boolean) : Sent

    /** Try again, after [wait] milliseconds if Signal asked for that. */
    data class Later(val wait: Long? = null) : Sent

    /** Not on Signal any more. */
    data object Gone : Sent

    /** Their safety number changed, which has to be accepted first. */
    data object NewKey : Sent

    /** Will not work, however often it is tried. */
    data class Refused(val why: String) : Sent
}

/** What the rest of the app is told once something is filed for good. */
interface Notices {
    fun arrived(message: Long)
    fun readElsewhere(chat: Long)
    fun typing(chat: Long, person: Long, started: Boolean)
    fun calling(from: Sender, person: Long, signals: CallSignals, waited: Long)
    fun groupCall(chat: Long, era: String?)
    fun filesGone()

    /** Something went wrong that should not have; it is only of use to whoever looks for the reason. */
    fun failed(error: Exception) = Unit
}

/** The connection to Signal. */
enum class Line {
    /** Not even tried, because the device is not linked. */
    OFF,
    CONNECTING,
    ONLINE,

    /** Lost, and tried again in a while. */
    WAITING,

    /** The account no longer knows this device; it has to be linked again. */
    SIGNED_OUT,

    /** Signal does not accept this version any more. */
    OUTDATED,
}

/** Keeps the phone awake while something is done, and wakes it in time. */
interface Power {
    /** Keeps it awake for a moment, for what is about to follow. */
    fun moment()

    /** Whether someone is looking at the screen. */
    val inUse: Boolean

    suspend fun <T> awake(block: suspend () -> T): T

    /** Waits, also while the phone sleeps. */
    suspend fun sleep(millis: Long)
}
