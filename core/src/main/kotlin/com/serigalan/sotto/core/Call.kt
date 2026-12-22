// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

/** With whom a call is. */
sealed interface Partner {
    data class Person(val person: Long) : Partner

    /** Everyone in a group who wants to; [id] is that of the group. */
    data class Group(val id: String) : Partner

    /** Whoever has the link; [key] is what it holds. */
    data class Link(val key: String) : Partner
}

/** How far a call is. */
enum class CallStage {
    /** We call, and their phone does not ring yet. */
    CALLING,

    /** Their phone rings. */
    RINGING,

    /** Ours does. */
    INCOMING,
    CONNECTING,

    /** Someone has to let us in. */
    WAITING,
    TALKING,

    /** The connection is gone for a moment. */
    RECONNECTING,
    ENDED,
}

/** How a call ended, as far as that is worth saying. */
enum class CallEnd {
    OVER, DECLINED, BUSY, NO_ANSWER, FAILED, OFFLINE,

    /** Answered or declined on another device of ours. */
    ELSEWHERE,

    /** They have not accepted us yet, so their phone does not ring for us. */
    NOT_ACCEPTED,

    // Only with several people.
    NOT_LET_IN, REMOVED, FULL,
}

/** One device of someone in a call of several. */
data class Speaker(val device: Long, val person: Long, val muted: Boolean)

/** A call as it is shown. */
data class Call(
    val partner: Partner,
    val outgoing: Boolean,
    val stage: CallStage,
    /** Whoever makes our phone ring for a group. */
    val by: Long? = null,
    /** When we began to talk. */
    val since: Long? = null,
    val muted: Boolean = false,
    val end: CallEnd? = null,
    /** Everyone else in a call of several, and who waits to be let in. */
    val speakers: List<Speaker> = emptyList(),
    val asking: List<Long> = emptyList(),
    /** Whether it is on us to let people in and to remove them. */
    val host: Boolean = false,
) {
    val several get() = partner !is Partner.Person
    val over get() = stage == CallStage.ENDED
}

/** A call that goes on in a group without us, or with us. */
data class Running(val era: String, val people: List<Long>)

/** A server that passes sound on where two phones do not reach each other. */
class Relay(val user: String, val password: String, val urls: List<String>, val host: String?)

class HttpAnswer(val status: Int, val body: ByteArray)

/** What calls need of Signal besides handing over messages. */
interface CallLine {
    /** Null without a connection. */
    suspend fun relays(): List<Relay>?

    /** Proves to the server for calls that we belong to a group. */
    suspend fun proof(group: String): Bytes?

    /** The accounts of everyone in a group, each with the name that server knows them by. */
    suspend fun members(group: String): List<Pair<String, Bytes>>

    /** The public keys of someone and of ourselves, 32 bytes each; what encrypts the sound is bound to them. */
    suspend fun keys(aci: String): Pair<Bytes, Bytes>?

    /** Shows the server for calls that someone on Signal asks about the call of a link, but not who. */
    suspend fun linkPass(key: Bytes): Bytes?

    /** Allows to make a new link: the proof for it, and by what the server is to tell who may ask about it. */
    suspend fun linkTicket(room: Bytes, key: Bytes): Pair<Bytes, Bytes>?

    /** By this it is known that Signal vouches for the people in a call with a link. */
    val endorser: Bytes

    /** Says something to those in the call behind a link for whom Signal vouches. */
    suspend fun tell(key: Bytes, to: Vouched, content: CallSignals, sentAt: Long, how: How)

    /** A request to the server for calls; null when it was not reached. */
    suspend fun ask(method: String, url: String, headers: List<Pair<String, String>>, body: ByteArray?): HttpAnswer?
}

/** The same phone may have a call over the mobile network. */
fun interface OtherCalls {
    fun talking(): Boolean
}
