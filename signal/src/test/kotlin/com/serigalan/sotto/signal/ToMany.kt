// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import okio.Buffer
import org.signal.libsignal.protocol.ServiceId

/**
 * A message to many, taken apart as the server does: who gets it on which devices, and for each of them the few bytes
 * that are only theirs. Everything else is the same for all.
 */
internal class ToMany private constructor(val recipients: Map<ServiceId, List<Pair<Int, Int>>>, private val own: Map<ServiceId, ByteArray>, private val common: ByteArray) {

    fun messageFor(id: ServiceId): ByteArray = byteArrayOf(0x22) + own.getValue(id) + common

    companion object {
        fun parse(message: ByteArray): ToMany {
            val from = Buffer().write(message)
            check(from.readByte().toInt() == 0x23)
            var count = 0
            var shift = 0
            do {
                val byte = from.readByte().toInt()
                count = count or ((byte and 127) shl shift)
                shift += 7
            } while (byte and 128 != 0)
            val recipients = LinkedHashMap<ServiceId, List<Pair<Int, Int>>>()
            val own = HashMap<ServiceId, ByteArray>()
            repeat(count) {
                val id = ServiceId.parseFromFixedWidthBinary(from.readByteArray(17))
                val devices = ArrayList<Pair<Int, Int>>()
                do {
                    val device = from.readByte().toInt()
                    val rest = from.readShort().toInt()
                    devices += device to (rest and 0x3FFF)
                } while (rest and 0x8000 != 0)
                recipients[id] = devices
                own[id] = from.readByteArray(48)
            }
            return ToMany(recipients, own, from.readByteArray())
        }
    }
}
