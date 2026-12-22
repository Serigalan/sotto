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
    class Says(val aci: String?, val group: String?, val data: Bytes, val urgent: Boolean, val only: List<String> = emptyList()) : Heard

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
