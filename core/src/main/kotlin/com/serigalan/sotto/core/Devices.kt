// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.SottoDb
import kotlinx.coroutines.flow.Flow

/** The main device is always the first: Signal gives it this number. */
const val MAIN_DEVICE = 1L

/** Whether this phone is the main device of the account. */
val SottoDb.isMain: Boolean get() = this[Account.DEVICE] == MAIN_DEVICE

/** The devices of the account. */
interface Devices {
    /**
     * Makes this phone the main device. Signal forgets every other one then, also the one that was it so far. A [code]
     * is only needed where the account was set up to ask for one.
     */
    suspend fun becomeMain(code: Int? = null): MainResult

    /** All but this one; null without a connection. */
    suspend fun others(): List<OtherDevice>?

    /**
     * Adds the device that shows a code with this [url]; with [history] it gets all that was written so far. Whoever stops
     * collecting while that is [AddStep.Copying] leaves the device linked, but without it.
     */
    fun add(url: String, history: Boolean): Flow<AddStep>

    /** Takes a device off the account. */
    suspend fun remove(device: Int): Boolean
}

enum class MainResult {
    DONE, OFFLINE,

    /** The recovery key of the account is not known here, and there is nothing else to prove by whose account it is. */
    NO_KEY,

    /** Signal does not take the recovery key. */
    REFUSED,
    NEEDS_CODE, WRONG_CODE,

    /** The account is locked, and what is known here does not open it. */
    LOCKED,
    TOO_OFTEN, FAILED,
}

class OtherDevice(val number: Int, val name: String?, /** To the day; Signal does not tell it any closer. */ val seenAt: Long)

sealed interface AddStep {
    /** The device is being let in. */
    data object Linking : AddStep

    /** It is one of the account now, and the history is on its way: first the [files] that Signal does not have any more, of which [done] are there. */
    data class Copying(val done: Int = 0, val files: Int = 0) : AddStep
    data object Done : AddStep

    enum class Failed : AddStep {
        OFFLINE,

        /** Not a code of a new device. */
        NO_CODE,

        /** Nobody waits for an answer to this code any more. */
        EXPIRED, TOO_MANY_DEVICES,

        /** It would need something that this account or this app does not have. */
        OUTDATED,

        /** The device is linked, but without what was written so far. */
        WITHOUT_HISTORY,
        OTHER,
    }
}
