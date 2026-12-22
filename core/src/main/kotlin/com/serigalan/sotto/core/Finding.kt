// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

/** By what someone is looked for who is not among the contacts. */
sealed interface Wanted {
    /** "+491515550100" */
    data class Number(val number: String) : Wanted

    /** "ada.42" */
    data class Username(val name: String) : Wanted

    /** What a link to a username has behind `https://signal.me/#eu/`. */
    data class Link(val code: String) : Wanted
}

sealed interface FindResult {
    class Found(val person: Long) : FindResult

    enum class Not : FindResult {
        /** Nobody on Signal is reached by it. */
        NOBODY,

        /** No number or username at all. */
        WRONG,
        OFFLINE,

        /** Signal lets nobody ask that often. */
        TOO_OFTEN,
    }
}

fun interface Finding {
    suspend fun find(wanted: Wanted): FindResult
}
