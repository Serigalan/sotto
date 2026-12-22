// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.KeyKind
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import kotlin.random.Random
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/** Makes keys that others need to write to us first. */
internal object KeyMaker {
    /** Numbers of keys have 24 bits, and 0 is not used. */
    private const val NUMBERS = 0xFFFFFF

    fun firstNumber(): Int = Random.nextInt(1, NUMBERS)

    fun next(number: Int, by: Int = 1): Int = (number + by - 1) % (NUMBERS - 1) + 1

    fun signed(id: Int, owner: IdentityKeyPair, now: Long): SignedPreKeyRecord {
        val pair = ECKeyPair.generate()
        return SignedPreKeyRecord(id, now, pair, owner.privateKey.calculateSignature(pair.publicKey.serialize()))
    }

    fun quantum(id: Int, owner: IdentityKeyPair, now: Long): KyberPreKeyRecord {
        val pair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        return KyberPreKeyRecord(id, now, pair, owner.privateKey.calculateSignature(pair.publicKey.serialize()))
    }
}

/**
 * Sees to it that Signal has keys of ours to give out: some that are used once, refilled before they run out, and
 * two that last and are renewed every other day. New keys are kept here before Signal gets their public halves.
 */
internal class KeyKeeper(private val service: Service, private val store: Store, private val clock: Clock) {

    suspend fun check(): Reply<Unit> {
        for (owner in Owner.entries) {
            if (store.read { this[if (owner == Owner.ACI) Account.ACI_KEYS else Account.PNI_KEYS] } == null) continue
            val reply = refill(owner)
            if (reply is Reply.Later) return reply
            val renewed = renew(owner)
            if (renewed is Reply.Later) return renewed
        }
        store.write { keysQueries.dropRetired(clock.now() - KEEP_RETIRED) }
        return Reply.Ok(Unit)
    }

    private fun kind(owner: Owner) = if (owner == Owner.ACI) ServiceId.Kind.ACI else ServiceId.Kind.PNI

    private suspend fun refill(owner: Owner): Reply<Unit> {
        val counts = when (val reply = service.keyCounts(kind(owner))) {
            is Reply.Ok -> reply.value
            is Reply.Later -> return reply
            is Reply.No -> return reply
        }
        if (counts.plain >= LOW && counts.quantum >= LOW) return Reply.Ok(Unit)
        val (plain, quantum) = store.write {
            val ring = Keyring(this, owner, clock.now())
            val identity = ring.identityKeyPair
            val plain = if (counts.plain < LOW) numbers(NEXT_PLAIN.getValue(owner), AT_ONCE).map { PreKeyRecord(it, ECKeyPair.generate()) } else emptyList()
            val quantum = if (counts.quantum < LOW) numbers(NEXT_QUANTUM.getValue(owner), AT_ONCE).map { KeyMaker.quantum(it, identity, clock.now()) } else emptyList()
            for (key in plain) ring.put(KeyKind.ONE_TIME, key.id, key.serialize())
            for (key in quantum) ring.put(KeyKind.KYBER, key.id, key.serialize())
            plain to quantum
        }
        return service.leaveKeys(kind(owner), plain, quantum)
    }

    private suspend fun renew(owner: Owner): Reply<Unit> {
        val now = clock.now()
        val latest = store.read { keysQueries.prekeys(owner, KeyKind.SIGNED).executeAsList().firstOrNull { it.retired_at == null } }
        if (latest != null && now - latest.created_at < RENEW_AFTER) return Reply.Ok(Unit)
        val (signed, last) = store.write {
            val ring = Keyring(this, owner, now)
            val identity = ring.identityKeyPair
            val signed = KeyMaker.signed(numbers(NEXT_SIGNED.getValue(owner), 1).single(), identity, now)
            val last = KeyMaker.quantum(numbers(NEXT_QUANTUM.getValue(owner), 1).single(), identity, now)
            ring.put(KeyKind.SIGNED, signed.id, signed.serialize())
            ring.put(KeyKind.LAST_RESORT, last.id, last.serialize())
            signed to last
        }
        val reply = service.leaveLastingKeys(kind(owner), signed, last)
        store.write {
            if (reply is Reply.Ok) {
                // The ones before may still be in use by messages under way.
                keysQueries.retirePrekeys(now, owner, KeyKind.SIGNED, signed.id.toLong())
                keysQueries.retirePrekeys(now, owner, KeyKind.LAST_RESORT, last.id.toLong())
            } else {
                keysQueries.dropPrekey(owner, KeyKind.SIGNED, signed.id.toLong())
                keysQueries.dropPrekey(owner, KeyKind.LAST_RESORT, last.id.toLong())
            }
        }
        return reply
    }

    private fun SottoDb.numbers(next: Key<Long>, count: Int): List<Int> {
        val first = this[next]?.toInt() ?: KeyMaker.firstNumber()
        this[next] = KeyMaker.next(first, count).toLong()
        return (0 until count).map { KeyMaker.next(first, it) }
    }

    companion object {
        private const val LOW = 10
        private const val AT_ONCE = 100
        private const val RENEW_AFTER = 2 * 24 * 3_600_000L
        private const val KEEP_RETIRED = 30 * 24 * 3_600_000L
        private val NEXT_PLAIN = Owner.entries.associateWith { Key.number("signal.next.plain.$it") }
        val NEXT_SIGNED = Owner.entries.associateWith { Key.number("signal.next.signed.$it") }
        val NEXT_QUANTUM = Owner.entries.associateWith { Key.number("signal.next.quantum.$it") }
    }
}
