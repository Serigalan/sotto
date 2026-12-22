// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.CallEngine
import com.serigalan.sotto.core.CallSignal
import com.serigalan.sotto.core.CallSignal.Hangup
import com.serigalan.sotto.core.CallSignal.Kind
import com.serigalan.sotto.core.Heard
import com.serigalan.sotto.core.Heard.Moves.What
import com.serigalan.sotto.core.Heard.Room.Connected
import com.serigalan.sotto.core.Heard.Room.Joined
import com.serigalan.sotto.core.HttpAnswer
import com.serigalan.sotto.core.Relay
import com.serigalan.sotto.core.Sender
import kotlin.random.Random

/** Where the voices of groups meet, made up for the tests. */
internal class ToyRooms {
    class Room(val era: String, val creator: String) {
        val inside = LinkedHashMap<ToyEngine, Boolean>()
    }

    val rooms = HashMap<String, Room>()

    fun changed(group: String) {
        val room = rooms[group] ?: return
        val people = room.inside.keys.map { it.aci }
        for (engine in room.inside.keys.toList()) engine.sees(room, people)
        if (room.inside.isEmpty()) rooms -= group
    }
}

/**
 * Says and hears the same things as RingRTC, in the same order, but carries no sound. What the phones tell each other
 * directly once they are connected goes along as another route here.
 */
internal class ToyEngine(val aci: String, private val device: Int, private val rooms: ToyRooms, private val report: (Heard) -> Unit) : CallEngine {
    private class One(val number: Long, val aci: String, val outgoing: Boolean, var device: Int? = null)

    private var one: One? = null
    var relays: List<Relay>? = null
    var muted: Boolean? = null
    var keys: Pair<Bytes, Bytes>? = null

    override fun call(aci: String) {
        one = One(Random.nextLong(), aci, true)
        report(Heard.Starts(aci, one!!.number, outgoing = true))
    }

    override fun proceed(call: Long, relays: List<Relay>) {
        val one = one?.takeIf { it.number == call } ?: return
        this.relays = relays
        if (one.outgoing) report(Heard.Sends(one.aci, call, listOf(CallSignal(Kind.OFFER, call, NOTHING)), null))
        else {
            report(Heard.Moves(one.aci, What.RINGS_HERE))
            report(Heard.Sends(one.aci, call, listOf(CallSignal(Kind.ANSWER, call, NOTHING)), one.device))
        }
    }

    override fun signal(from: Sender, signal: CallSignal, age: Long, theirKey: Bytes, ourKey: Bytes) {
        keys = theirKey to ourKey
        val now = one
        if (signal.kind == Kind.OFFER) {
            if (age > 60) return report(Heard.Moves(from.aci, What.MISSED))
            if (now != null) {
                report(Heard.Moves(from.aci, What.MISSED))
                return report(Heard.Sends(from.aci, signal.callId, listOf(CallSignal(Kind.BUSY, signal.callId)), from.device))
            }
            one = One(signal.callId, from.aci, false, from.device)
            return report(Heard.Starts(from.aci, signal.callId, outgoing = false))
        }
        if (now?.number != signal.callId) return
        when (signal.kind) {
            Kind.ANSWER -> if (now.device == null) report(Heard.Moves(from.aci, What.RINGS_THERE))
            Kind.ICE -> {
                now.device = from.device
                report(Heard.Moves(from.aci, What.CONNECTED))
                report(Heard.Sends(from.aci, now.number, listOf(CallSignal(Kind.HANGUP, now.number, hangup = Hangup.ACCEPTED, device = from.device)), null))
            }
            Kind.BUSY -> ends(Heard.Why.BUSY)
            Kind.HANGUP -> when (signal.hangup) {
                Hangup.NORMAL -> {
                    ends(Heard.Why.THEY_HUNG_UP)
                    if (now.outgoing) report(Heard.Sends(from.aci, now.number, listOf(CallSignal(Kind.HANGUP, now.number, hangup = Hangup.DECLINED, device = from.device)), null))
                }
                Hangup.ACCEPTED -> if (signal.device != device) ends(Heard.Why.ACCEPTED_ELSEWHERE)
                Hangup.DECLINED -> if (signal.device != device) ends(Heard.Why.DECLINED_ELSEWHERE)
                Hangup.BUSY -> if (signal.device != device) ends(Heard.Why.DECLINED_ELSEWHERE)
                Hangup.NEED_PERMISSION -> ends(Heard.Why.NOT_ACCEPTED)
            }
            else -> Unit
        }
    }

    private fun ends(why: Heard.Why) {
        val gone = one ?: return
        one = null
        report(Heard.Ends(gone.aci, why))
    }

    override fun handedOver(call: Long, done: Boolean) {
        if (!done && one?.number == call) ends(Heard.Why.FAILED)
    }

    override fun accept(call: Long) {
        val one = one!!
        report(Heard.Sends(one.aci, call, listOf(CallSignal(Kind.ICE, call, NOTHING)), one.device))
        report(Heard.Moves(one.aci, What.CONNECTED))
    }

    override fun drop(call: Long) {
        if (one?.number == call) one = null
    }

    override fun hangUp() {
        val one = one ?: return
        report(Heard.Sends(one.aci, one.number, listOf(CallSignal(Kind.HANGUP, one.number)), one.device))
        ends(Heard.Why.WE_HUNG_UP)
    }

    override fun mute(on: Boolean) {
        muted = on
    }

    override fun answered(request: Long, answer: HttpAnswer?) = Unit

    // With several people: the group, whether it was proved, and who belongs to it.
    private var group: String? = null
    private var proved = false
    private var members = emptyList<String>()
    private var inside = false
    private val rings = HashMap<Long, String>()

    override fun open(group: String) {
        this.group = group
        proved = false
        inside = false
        report(Heard.Room(Connected.SOON, Joined.NO))
        report(Heard.WantsProof)
        report(Heard.WantsMembers)
    }

    override fun prove(proof: Bytes) {
        proved = proof.size > 0
        report(Heard.Room(Connected.YES, Joined.NO))
    }

    override fun members(members: List<Pair<String, Bytes>>) {
        this.members = members.map { it.first }
    }

    override fun enter() {
        val group = group!!
        check(proved && aci in members) { "not let in" }
        inside = true
        val room = rooms.rooms.getOrPut(group) { ToyRooms.Room("era${Random.nextInt(1000)}", aci) }
        room.inside[this] = false
        report(Heard.Room(Connected.YES, Joined.YES))
        rooms.changed(group)
    }

    fun sees(room: ToyRooms.Room, people: List<String>) {
        report(Heard.Speakers(room.inside.entries.filter { it.key !== this }.map { (other, muted) -> Triple(other.device.toLong(), other.aci, muted) }))
        report(Heard.Inside(room.era, room.creator, people, emptyList()))
    }

    override fun muteThere(on: Boolean) {
        val room = rooms.rooms[group ?: return] ?: return
        room.inside[this] = on
        rooms.changed(group!!)
    }

    override fun ringAll() {
        val ring = numberOf(rooms.rooms.getValue(group!!).era)
        report(Heard.Says(null, group, Bytes("ring $ring".encodeToByteArray()), urgent = true))
    }

    override fun message(from: Sender, data: Bytes, age: Long) {
        val (what, ring) = data.array.decodeToString().split(' ')
        val number = ring.toLong()
        val room = rooms.rooms.entries.find { numberOf(it.value.era) == number }?.key ?: rings[number] ?: return
        rings[number] = room
        val to = when (what) {
            "ring" -> if (age > 60) Heard.Rings.What.TOO_LATE else Heard.Rings.What.BEGINS
            else -> Heard.Rings.What.CANCELLED
        }
        report(Heard.Rings(room, number, from.aci, to))
    }

    override fun declineRing(group: String, ring: Long) = Unit

    override fun leave() {
        val group = group ?: return
        this.group = null
        val room = rooms.rooms[group]
        room?.inside?.remove(this)
        report(Heard.RoomEnds(Heard.Why.WE_HUNG_UP))
        rooms.changed(group)
    }

    override fun peek(group: String, proof: Bytes, members: List<Pair<String, Bytes>>) {
        val room = rooms.rooms[group]
        report(Heard.Peeked(group, room?.era, room?.creator, room?.inside?.keys?.map { it.aci }.orEmpty()))
    }

    override fun numberOf(era: String): Long = era.hashCode().toLong()

    private companion object {
        val NOTHING = Bytes(ByteArray(0))
    }
}
