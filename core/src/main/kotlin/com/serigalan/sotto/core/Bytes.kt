// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import java.util.Base64

/** Bytes that are equal when their content is, which arrays are not. */
class Bytes(val array: ByteArray) {
    val size: Int get() = array.size

    fun base64(): String = Base64.getEncoder().encodeToString(array)

    override fun equals(other: Any?): Boolean = other is Bytes && array.contentEquals(other.array)
    override fun hashCode(): Int = array.contentHashCode()
    override fun toString(): String = "Bytes($size)"

    companion object {
        fun ofBase64(text: String): Bytes = Bytes(Base64.getDecoder().decode(text))
    }
}
