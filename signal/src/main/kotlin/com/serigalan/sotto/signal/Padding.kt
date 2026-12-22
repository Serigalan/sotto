// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

/** Signal fills messages up to multiples of 80 bytes, so that their length says little about what is in them. */
internal object Padding {
    private const val BLOCK = 80
    private const val END: Byte = 0x80.toByte()

    fun add(content: ByteArray): ByteArray {
        // One byte less than whole blocks: the encryption adds the last one.
        val size = (content.size + 2 + BLOCK - 1) / BLOCK * BLOCK - 1
        return content.copyOf(size).also { it[content.size] = END }
    }

    fun strip(padded: ByteArray): ByteArray {
        val end = padded.indexOfLast { it != 0.toByte() }
        return if (end >= 0 && padded[end] == END) padded.copyOf(end) else padded
    }
}
