// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.GroupRef
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams

// Signal is moving from names as text to names as bytes. Both are written, and either is read.

internal fun aciBytes(aci: String): ByteString = UUID.fromString(aci).let { id ->
    ByteBuffer.allocate(16).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array().toByteString()
}

/** An address as bytes: of an account like its ACI, of a phone number with one byte before it that says so. */
internal fun addressBytes(address: String): ByteString = ServiceId.parseFromString(address).toServiceIdBinary().toByteString()

/** Whoever is named in one of two fields, by account or by phone number. */
internal fun addressOf(binary: ByteString?, text: String?): String? = serviceId(binary, text)?.toServiceIdString()

/** The ACI in one of two fields, or null if there is none or it makes no sense. */
internal fun aciOf(binary: ByteString?, text: String?): String? = serviceId(binary, text)?.takeIf { it is ServiceId.Aci }?.toServiceIdString()

internal fun serviceId(binary: ByteString?, text: String?): ServiceId? = try {
    when {
        binary != null && binary.size > 0 -> ServiceId.parseFromBinary(binary.toByteArray())
        !text.isNullOrEmpty() -> ServiceId.parseFromString(text)
        else -> null
    }
} catch (_: ServiceId.InvalidServiceIdException) {
    null
}

internal fun Bytes.wire(): ByteString = array.toByteString()
internal fun ByteString.kept(): Bytes = Bytes(toByteArray())

/** The name of the group behind a master key, as it is kept in the database. */
internal fun groupId(masterKey: ByteArray): String? = try {
    Base64.getEncoder().encodeToString(GroupSecretParams.deriveFromMasterKey(GroupMasterKey(masterKey)).publicParams.groupIdentifier.serialize())
} catch (_: InvalidInputException) {
    null
}

internal fun groupRef(masterKey: ByteString?, revision: Int?, change: ByteString? = null): GroupRef? {
    val key = masterKey?.toByteArray() ?: return null
    return GroupRef(groupId(key) ?: return null, Bytes(key), (revision ?: 0).toLong(), change?.takeIf { it.size > 0 }?.kept())
}
