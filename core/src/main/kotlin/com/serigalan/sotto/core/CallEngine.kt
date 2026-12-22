// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

/**
 * What carries the voices: RingRTC, or something made up for a test. People are named by their account here, and calls by
 * the number both sides have for them. It answers only by what it reports as [Heard]. All calls come from one thread.
 */
interface CallEngine {
    /** Begins a call; answered with [Heard.Starts]. */
    fun call(aci: String)

    /** Lets a call that started go on, once it is known by which servers. */
    fun proceed(call: Long, relays: List<Relay>)

    /** Something the phone at the other end says about a call. [age] in seconds. */
    fun signal(from: Sender, signal: CallSignal, age: Long, theirKey: Bytes, ourKey: Bytes)

    /** Whether what was reported with [Heard.Sends] reached the other end; only then the next one is reported. */
    fun handedOver(call: Long, done: Boolean)
    fun accept(call: Long)

    /** Ends a call without telling anyone. */
    fun drop(call: Long)
    fun hangUp()
    fun mute(on: Boolean)

    /** What the phones in a call of several say to each other. */
    fun message(from: Sender, data: Bytes, age: Long)

    fun answered(request: Long, answer: HttpAnswer?)

    // With several people.

    /** Connects to the call of a group; [enter] is to follow once it is reported as connected. */
    fun open(group: String)
    fun enter()
    fun prove(proof: Bytes)
    fun members(members: List<Pair<String, Bytes>>)
    fun muteThere(on: Boolean)
    fun ringAll()
    fun leave()
    fun declineRing(group: String, ring: Long)

    /** Asks who is in the call of a group without joining it; answered with [Heard.Peeked]. */
    fun peek(group: String, proof: Bytes, members: List<Pair<String, Bytes>>)

    /** The number of the call in [era], as all devices work it out. */
    fun numberOf(era: String): Long

    // With a link.

    /** As [open], for the call behind a link; whoever has the [admin] key looks after it. */
    fun openLink(key: Bytes, admin: Bytes?, pass: Bytes, endorser: Bytes)
    fun admit(aci: String, yes: Boolean)
    fun remove(device: Long)
    val links: LinkEngine
}

/** Signal's word, good until a point in time, that these people are in the same call; it lets us write to them unknown. */
class Vouched(val until: Long, val people: Map<String, Bytes>)

/** How a link is on the server. */
class LinkState(val name: String, val asks: Boolean, val expiresAt: Long)

sealed interface LinkAnswer {
    class Is(val state: LinkState) : LinkAnswer

    enum class Not : LinkAnswer {
        /** Never there, deleted or too old. */
        THERE,
        ALLOWED, FAILED,
    }
}

/** Links to calls: what they hold, and what the server knows of them. A [pass] shows that one may ask. */
interface LinkEngine {
    fun newKey(): Bytes
    fun newAdminKey(): Bytes
    fun roomOf(key: Bytes): Bytes

    /** The key as it stands in a link, and back; null when it is none. */
    fun write(key: Bytes): String
    fun parse(text: String): Bytes?

    suspend fun read(key: Bytes, pass: Bytes): LinkAnswer
    suspend fun create(key: Bytes, admin: Bytes, ticket: Pair<Bytes, Bytes>, asks: Boolean): LinkAnswer
    suspend fun rename(key: Bytes, admin: Bytes, pass: Bytes, name: String): LinkAnswer
    suspend fun setAsks(key: Bytes, admin: Bytes, pass: Bytes, asks: Boolean): LinkAnswer

    /** True once it is gone. */
    suspend fun delete(key: Bytes, admin: Bytes, pass: Bytes): Boolean

    /** How many are in the call; null when nobody knows. */
    suspend fun count(key: Bytes, pass: Bytes): Int?
}

/** What the engine reports. */
sealed interface Heard {
    class Starts(val aci: String, val call: Long, val outgoing: Boolean) : Heard

    class Moves(val aci: String, val what: What) : Heard {
        enum class What {
            RINGS_THERE, RINGS_HERE, CONNECTED, LOST, BACK,

            /** Someone called while we were talking, or so long ago that it is over. */
            MISSED,
        }
    }

    class Ends(val aci: String, val why: Why) : Heard

    enum class Why { WE_HUNG_UP, THEY_HUNG_UP, NOT_ACCEPTED, ACCEPTED_ELSEWHERE, DECLINED_ELSEWHERE, BUSY, TIMEOUT, NOT_LET_IN, REMOVED, FULL, FAILED }

    /** To one device of the person, or to all. */
    class Sends(val aci: String, val call: Long, val signals: List<CallSignal>, val device: Int?) : Heard

    /** What the phones in a call of several say to each other: to one person, or to those of the group in [only], or to all. */
    class Says(
        val aci: String?, val group: String?, val data: Bytes, val urgent: Boolean, val only: List<String> = emptyList(),
        /** In a call with a link: to everyone whom Signal vouches for. */
        val vouched: Vouched? = null,
    ) : Heard

    class Asks(val request: Long, val method: String, val url: String, val headers: List<Pair<String, String>>, val body: ByteArray?) : Heard

    class Rings(val group: String, val ring: Long, val aci: String, val what: What) : Heard {
        enum class What { BEGINS, TOO_LATE, ACCEPTED_ELSEWHERE, DECLINED_ELSEWHERE, WHILE_BUSY, CANCELLED }
    }

    // About the call of several we are in, or about to be.
    data object WantsProof : Heard
    data object WantsMembers : Heard

    class Room(val connected: Connected, val joined: Joined) : Heard {
        enum class Connected { NO, SOON, YES, LOST }
        enum class Joined { NO, SOON, WAITING, YES }
    }

    class Speakers(val all: List<Triple<Long, String, Boolean>>) : Heard

    /** Who is in it, as the server says; [era] names this call, until everyone has left. */
    class Inside(val era: String?, val creator: String?, val people: List<String>, val waiting: List<String>) : Heard
    class RoomEnds(val why: Why) : Heard

    class Peeked(val group: String, val era: String?, val creator: String?, val people: List<String>) : Heard
}
