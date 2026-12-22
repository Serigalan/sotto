// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.SafetyNumber
import com.serigalan.sotto.core.SafetyNumbers
import com.serigalan.sotto.core.get
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.Store
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.fingerprint.Fingerprint
import org.signal.libsignal.protocol.fingerprint.FingerprintParsingException
import org.signal.libsignal.protocol.fingerprint.FingerprintVersionMismatchException
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

/** Safety numbers: made from both accounts and their keys in the way all of Signal's apps do it. */
internal class Fingerprints(private val store: Store, private val profiles: Profiles) : SafetyNumbers {

    override suspend fun with(person: Long): SafetyNumber? =
        fingerprint(person)?.let { SafetyNumber(it.displayableFingerprint.displayText, Bytes(it.scannableFingerprint.serialized)) }

    override suspend fun compare(person: Long, scanned: ByteArray): Boolean? = try {
        fingerprint(person)?.scannableFingerprint?.compareTo(scanned)
    } catch (_: FingerprintParsingException) {
        null
    } catch (_: FingerprintVersionMismatchException) {
        null
    }

    private suspend fun fingerprint(person: Long): Fingerprint? {
        // Whoever never wrote is only known by the profile, which tells the key as well.
        if (store.read { key(person) } == null) profiles.read(person)
        return store.read {
            val theirs = key(person) ?: return@read null
            val aci = personQueries.byId(person).executeAsOne().aci!!
            NumericFingerprintGenerator(ROUNDS).createFor(
                VERSION, bytes(this[Account.ACI]!!), IdentityKeyPair(this[Account.ACI_KEYS]!!.array).publicKey, bytes(aci), theirs,
            )
        }
    }

    private fun com.serigalan.sotto.store.SottoDb.key(person: Long): IdentityKey? =
        personQueries.byId(person).executeAsOneOrNull()?.aci?.let { keysQueries.identityOf(Owner.ACI, it).executeAsOneOrNull() }?.let { IdentityKey(it.key) }

    private fun bytes(aci: String) = ServiceId.Aci.parseFromString(aci).toServiceIdBinary()

    private companion object {
        const val VERSION = 2
        const val ROUNDS = 5200
    }
}
