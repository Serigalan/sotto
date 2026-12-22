// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.util.Optional
import org.signal.libsignal.metadata.SealedSessionCipher
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.metadata.protocol.UnidentifiedSenderMessageContent
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.DecryptionErrorMessage
import org.signal.libsignal.protocol.message.PlaintextContent
import org.signal.libsignal.protocol.state.PreKeyBundle

/** One message, encrypted for one device. */
internal class ForDevice<T>(val device: Int, val registration: Int, val message: T)

/** What a recipient is to do when a message cannot be opened. */
internal enum class Hint(val value: Int) {
    /** It will be sent again when asked for. */
    RESENDABLE(UnidentifiedSenderMessageContent.CONTENT_HINT_RESENDABLE),

    /** Not worth mentioning. */
    IMPLICIT(UnidentifiedSenderMessageContent.CONTENT_HINT_IMPLICIT),
}

/** Encrypts for the devices of a person. Like the [Keyring] it is used inside a transaction only. */
internal class Sealing(private val ring: Keyring) {
    private val local = SignalProtocolAddress(ring.id, ring.device)

    /** Agrees on a session with a device from the keys it left on the server. */
    fun meet(name: String, bundle: PreKeyBundle) {
        val address = SignalProtocolAddress(name, bundle.deviceId)
        SessionBuilder(ring, address, local).process(bundle)
    }

    private fun registration(address: SignalProtocolAddress): Int = checkNotNull(ring.sessionOf(address)) { "no session" }.remoteRegistrationId

    /** Encrypts so that the server learns who sent it. */
    fun openly(name: String, devices: List<Int>, content: ByteArray): List<ForDevice<CiphertextMessage>> {
        val padded = Padding.add(content)
        return devices.map { device ->
            val address = SignalProtocolAddress(name, device)
            val message = SessionCipher(ring, local, address).encrypt(padded)
            ForDevice(device, registration(address), message)
        }
    }

    /** Encrypts so that only the recipient learns who sent it. */
    fun sealed(name: String, devices: List<Int>, content: ByteArray, certificate: SenderCertificate, hint: Hint, group: ByteArray?): List<ForDevice<ByteArray>> =
        openly(name, devices, content).map { ForDevice(it.device, it.registration, seal(name, it.device, it.message, certificate, hint, group)) }

    private fun seal(name: String, device: Int, message: CiphertextMessage, certificate: SenderCertificate, hint: Hint, group: ByteArray?): ByteArray {
        val content = UnidentifiedSenderMessageContent(message, certificate, hint.value, Optional.ofNullable(group))
        return cipher(certificate).encrypt(SignalProtocolAddress(name, device), content)
    }

    fun cipher(certificate: SenderCertificate) =
        SealedSessionCipher(ring, java.util.UUID.fromString(certificate.senderUuid), certificate.senderE164.orElse(null), certificate.senderDeviceId)

    /** A complaint about a message that could not be opened. It is sent without encryption, which just failed. */
    fun complaint(name: String, device: Int, error: ByteArray): ForDevice<CiphertextMessage>? {
        val address = SignalProtocolAddress(name, device)
        // Its session was put aside, but still knows the registration.
        val session = ring.sessionOf(address) ?: return null
        return ForDevice(device, session.remoteRegistrationId, PlaintextContent(DecryptionErrorMessage(error)))
    }
}
