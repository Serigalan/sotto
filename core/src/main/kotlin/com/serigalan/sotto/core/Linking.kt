// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import kotlinx.coroutines.flow.Flow

/** Makes this phone a device of an existing account. */
interface Linking {
    /**
     * Offers codes for the main device to scan until one was, and then registers. [name] is what the main device
     * shows for this one. Collecting the flow does the work, and ends with [LinkStep.Linked] or [LinkStep.Failed].
     */
    fun link(name: String): Flow<LinkStep>
}

sealed interface LinkStep {
    data object Connecting : LinkStep

    /** To be shown as a QR code; replaced before it runs out. */
    data class Code(val url: String) : LinkStep

    /** Scanned and confirmed; the device is being added. */
    data object Registering : LinkStep
    data object Linked : LinkStep
    data class Failed(val why: Why) : LinkStep

    enum class Why {
        /** No connection to Signal. */
        OFFLINE,

        /** The code was too old, or used already. */
        EXPIRED,

        /** The account has as many devices as it may have. */
        TOO_MANY_DEVICES,

        /** The account needs something this version cannot do. */
        OUTDATED,
        OTHER,
    }
}
