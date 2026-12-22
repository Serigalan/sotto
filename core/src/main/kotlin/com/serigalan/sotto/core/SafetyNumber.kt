// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

/** Two people whose phones show the same number have nobody in between them. */
class SafetyNumber(
    /** 60 digits. */
    val digits: String,
    /** The same for another phone to scan. */
    val code: Bytes,
)

interface SafetyNumbers {
    /** Null as long as nothing of the other's keys is known. */
    suspend fun with(person: Long): SafetyNumber?

    /** Whether what was scanned from the other phone fits; null when it is no safety number at all. */
    suspend fun compare(person: Long, scanned: ByteArray): Boolean?
}
