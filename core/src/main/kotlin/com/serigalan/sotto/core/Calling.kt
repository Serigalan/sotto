// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Calls, as they go. What the user does, what the other phones say and what the engine reports all come into one queue
 * and are dealt with one after the other. Whatever takes its time, such as asking a server, goes on beside it and comes
 * back into the queue with its answer.
 */
class Calling(
    private val store: Store, private val post: Post, private val line: CallLine, private val clock: Clock, private val times: Times,
    private val notices: Notices, private val others: OtherCalls, private val worked: () -> Unit, makeEngine: (report: (Heard) -> Unit) -> CallEngine,
) {
    private val shown = MutableStateFlow<Call?>(null)

    /** The call there is, and for a moment also one that just ended. */
    val call: StateFlow<Call?> = shown

    private val going = MutableStateFlow<Map<String, Running>>(emptyMap())

    /** The groups in which there is a call. */
    val running: StateFlow<Map<String, Running>> = going

    /** What is behind the call shown. */
    private class Current(val partner: Partner, val aci: String?, val outgoing: Boolean, val at: Long) {
        /** The number both sides have for it; in a group that of the ringing. */
        var number: Long? = null
        var accepted = false

        // In a call of several.
        var entered = false
        var era: String? = null
        var told = false
        val group get() = (partner as? Partner.Group)?.id
    }

    private var current: Current? = null

    // It takes a while to begin and some memory, so it is only there once there is a call.
    private val lazyEngine = lazy { makeEngine { heard -> then(vital = heard !is Heard.Peeked && heard !is Heard.Rings) { on(heard) } } }
    private val engine by lazyEngine

    private class Step(val vital: Boolean, val what: suspend () -> Unit)

    private val queue = Channel<Step>(Channel.UNLIMITED)
    private lateinit var beside: CoroutineScope

    /** Puts [what] into the queue. It is [vital] if the call there is cannot go on without it. */
    private fun then(vital: Boolean = true, what: suspend () -> Unit) {
        queue.trySend(Step(vital, what))
    }

    /** Does [what] beside the queue and goes on in it with the answer, unless [call] is over by then. */
    private fun <T> aside(call: Current?, what: suspend () -> T, answer: suspend (T) -> Unit) {
        beside.launch {
            val result = what()
            then(vital = call != null) { if (call == null || current === call) answer(result) }
        }
    }

    /** Deals with the queue until it is cancelled. To be run on one thread at a time. */
    suspend fun run() = coroutineScope {
        beside = this
        for (step in queue) try {
            step.what()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notices.failed(e)
            // The engine gave up. Whoever is in a call must not be left with a dead one.
            if (step.vital) current?.let { finish(it, CallEnd.FAILED) }
        }
    }

    // What the user does.

    fun call(person: Long) = then {
        if (current != null) return@then
        val aci = store.read { personQueries.byId(person).executeAsOneOrNull()?.takeIf { !it.blocked }?.aci } ?: return@then
        begin(Current(Partner.Person(person), aci, outgoing = true, clock.now()), CallStage.CALLING)
        engine.call(aci)
    }

    /** Joins the call in a group, or begins one. */
    fun join(group: String) = then {
        if (current != null) return@then
        begin(Current(Partner.Group(group), null, outgoing = true, clock.now()), CallStage.CONNECTING)
        engine.open(group)
    }

    /** Joins the call behind a link. */
    fun joinLink(key: String) = then {
        if (current != null) return@then
        val admin = store.read { callLinkQueries.linkByKey(key).executeAsOneOrNull()?.admin_key }?.let(::Bytes)
        val call = Current(Partner.Link(key), null, outgoing = true, clock.now())
        begin(call, CallStage.CONNECTING)
        show { it.copy(host = admin != null) }
        val link = Bytes.ofBase64(key)
        aside(call, { line.linkPass(link) }) { pass -> if (pass != null) engine.openLink(link, admin, pass, line.endorser) else finish(call, CallEnd.OFFLINE) }
    }

    /** Lets someone into our call, or not. */
    fun admit(person: Long, yes: Boolean) = then {
        val aci = store.read { aciOrNull(person) } ?: return@then
        engine.admit(aci, yes)
        // Nobody is asked about twice while the server gets to know.
        show { it.copy(asking = it.asking - person) }
    }

    fun remove(device: Long) = then { engine.remove(device) }

    fun accept() = then {
        val call = current?.takeIf { shown.value?.stage == CallStage.INCOMING } ?: return@then
        call.accepted = true
        show { it.copy(stage = CallStage.CONNECTING) }
        call.group?.let { engine.open(it) } ?: call.number?.let { engine.accept(it) }
    }

    /** Ends the call, or declines it while it rings. */
    fun hangUp() = then {
        val call = current ?: return@then
        val group = call.group
        when {
            call.partner is Partner.Person -> engine.hangUp()
            group != null && shown.value?.stage == CallStage.INCOMING -> {
                engine.declineRing(group, call.number!!)
                noteRing(call, CallResult.DECLINED)
                finish(call, null)
            }
            else -> engine.leave()
        }
    }

    fun mute(on: Boolean) = then {
        val call = current ?: return@then
        if (call.partner is Partner.Person) engine.mute(on) else engine.muteThere(on)
        show { it.copy(muted = on) }
    }

    /** Finds out whether there is a call in a group. */
    fun look(group: String) = then(vital = false) {
        if (current?.group == group) return@then
        aside(null, { line.proof(group)?.let { it to line.members(group) } }) { ticket -> if (ticket != null) engine.peek(group, ticket.first, ticket.second) }
    }

    // What the other phones say.

    /** Signals from another phone; they [waited] for so many milliseconds until we could be reached. */
    fun received(from: Sender, person: Long, signals: CallSignals, waited: Long) = then(vital = false) {
        if (signals.forDevice != null && signals.forDevice.toLong() != store.read { this[Account.DEVICE] }) return@then
        val age = (waited / 1000).coerceAtLeast(0)
        for (signal in signals.signals) when (signal.kind) {
            CallSignal.Kind.OFFER -> offered(from, person, signal, age)
            // While we are in no call of several, only that one rings is of interest.
            CallSignal.Kind.OPAQUE -> if (signal.data != null && (signal.urgent || shown.value?.several == true)) engine.message(from, signal.data, age)
            // They are about a call the engine has to know of already.
            else -> if (lazyEngine.isInitialized()) pass(from, signal, age)
        }
    }

    /** Someone in a group said that there is a call, or that they left it. */
    fun groupCalled(chat: Long) = then(vital = false) {
        store.read { chatQueries.byId(chat).executeAsOneOrNull()?.grp }?.let(::look)
    }

    private suspend fun offered(from: Sender, person: Long, signal: CallSignal, age: Long) {
        val known = store.read { personQueries.byId(person).executeAsOne().known }
        if (!known) {
            if (store.read { this[Choice.BLOCK_UNKNOWN] } == true) return
            refuse(from, CallSignal(CallSignal.Kind.HANGUP, signal.callId, hangup = CallSignal.Hangup.NEED_PERMISSION, device = store.read { this[Account.DEVICE]!!.toInt() }))
            return missed(person, signal.callId)
        }
        if (others.talking()) {
            refuse(from, CallSignal(CallSignal.Kind.BUSY, signal.callId))
            return missed(person, signal.callId)
        }
        pass(from, signal, age)
    }

    private fun refuse(from: Sender, signal: CallSignal) = aside(null, { post.toPerson(from.aci, CallSignals(listOf(signal), from.device), times.next(), How.NORMAL) }) {}

    private suspend fun pass(from: Sender, signal: CallSignal, age: Long) {
        val (theirs, ours) = line.keys(from.aci) ?: return
        engine.signal(from, signal, age, theirs, ours)
    }

    // What the engine reports.

    private suspend fun on(heard: Heard) {
        when (heard) {
            is Heard.Starts -> starts(heard)
            is Heard.Moves -> moves(heard)
            is Heard.Ends -> current?.takeIf { it.aci == heard.aci }?.let { ends(it, heard.why) }
            is Heard.Sends -> sends(heard)
            is Heard.Says -> says(heard)
            is Heard.Asks -> aside(null, { line.ask(heard.method, heard.url, heard.headers, heard.body) }) { engine.answered(heard.request, it) }
            is Heard.Rings -> rings(heard)
            is Heard.Peeked -> inside(heard.group, heard.era, heard.creator, heard.people)
            else -> current?.takeIf { it.partner !is Partner.Person }?.let { room(it, heard) }
        }
    }

    private suspend fun starts(heard: Heard.Starts) {
        val before = current
        val call = when {
            heard.outgoing -> before?.takeIf { it.aci == heard.aci }
            before == null -> Current(Partner.Person(store.write { person(heard.aci) }), heard.aci, outgoing = false, clock.now()).also { current = it }
            else -> null
        }
        if (call == null) return engine.drop(heard.call)
        call.number = heard.call
        // Without relays the two phones may still reach each other.
        aside(call, line::relays) { engine.proceed(heard.call, it.orEmpty()) }
    }

    private suspend fun moves(heard: Heard.Moves) {
        if (heard.what == Heard.Moves.What.MISSED) return missed(store.write { person(heard.aci) }, null)
        val call = current?.takeIf { it.aci == heard.aci } ?: return
        when (heard.what) {
            Heard.Moves.What.RINGS_THERE -> show { it.copy(stage = CallStage.RINGING) }
            Heard.Moves.What.RINGS_HERE -> begin(call, CallStage.INCOMING)
            Heard.Moves.What.CONNECTED -> {
                engine.mute(shown.value?.muted == true)
                show { it.copy(stage = CallStage.TALKING, since = it.since ?: clock.now()) }
                if (!call.outgoing) tell(call, accepted = true)
            }
            Heard.Moves.What.LOST -> show { it.copy(stage = CallStage.RECONNECTING) }
            Heard.Moves.What.BACK -> show { it.copy(stage = CallStage.TALKING) }
            Heard.Moves.What.MISSED -> Unit
        }
    }

    private suspend fun ends(call: Current, why: Heard.Why) {
        val talked = shown.value?.since != null
        val result = when {
            call.outgoing -> CallResult.PLACED
            talked || call.accepted || why == Heard.Why.ACCEPTED_ELSEWHERE -> CallResult.ANSWERED
            why == Heard.Why.WE_HUNG_UP || why == Heard.Why.DECLINED_ELSEWHERE -> CallResult.DECLINED
            else -> CallResult.MISSED
        }
        val person = (call.partner as Partner.Person).person
        noteCall(store, notices, Partner.Person(person), if (call.outgoing) null else person, result, call.number, call.at, clock.now())
        if (call.outgoing) tell(call, accepted = talked) else if (!talked && why == Heard.Why.WE_HUNG_UP) tell(call, accepted = false)
        val end = when (why) {
            Heard.Why.WE_HUNG_UP -> CallEnd.OVER
            Heard.Why.THEY_HUNG_UP -> if (talked || !call.outgoing) CallEnd.OVER else CallEnd.DECLINED
            Heard.Why.NOT_ACCEPTED -> CallEnd.NOT_ACCEPTED
            Heard.Why.ACCEPTED_ELSEWHERE, Heard.Why.DECLINED_ELSEWHERE -> CallEnd.ELSEWHERE
            Heard.Why.BUSY -> CallEnd.BUSY
            Heard.Why.TIMEOUT -> CallEnd.NO_ANSWER
            else -> CallEnd.FAILED
        }
        // A call that only rang here just stops ringing.
        finish(call, end.takeIf { call.outgoing || call.accepted })
    }

    private suspend fun missed(person: Long, number: Long?) = noteCall(store, notices, Partner.Person(person), person, CallResult.MISSED, number, clock.now(), clock.now())

    private fun sends(heard: Heard.Sends) {
        val urgent = heard.signals.any { it.kind == CallSignal.Kind.OFFER || it.kind == CallSignal.Kind.HANGUP }
        aside(null, { post.toPerson(heard.aci, CallSignals(heard.signals, heard.device), times.next(), if (urgent) How.NORMAL else How.QUIET) }) {
            engine.handedOver(heard.call, it is Sent.Done)
        }
    }

    private suspend fun says(heard: Heard.Says) {
        val content = CallSignals(listOf(CallSignal(CallSignal.Kind.OPAQUE, 0, heard.data, urgent = heard.urgent)), null)
        val how = if (heard.urgent) How.NORMAL else How.QUIET
        val aci = heard.aci
        val group = heard.group
        val link = (current?.partner as? Partner.Link)?.key
        if (heard.vouched != null) return aside(null, { if (link != null) line.tell(Bytes.ofBase64(link), heard.vouched, content, times.next(), how) }) {}
        if (aci != null) return aside(null, { post.toPerson(aci, content, times.next(), how) }) {}
        if (group == null) return
        val (ref, people) = membersOf(group) ?: return
        val to = heard.only.ifEmpty { people }
        aside(null, { post.toGroup(ref, to, content, times.next(), how) }) {}
    }

    private suspend fun membersOf(group: String): Pair<GroupRef, List<String>>? = store.read {
        val chat = chatQueries.byGroup(group).executeAsOneOrNull()?.id ?: return@read null
        groupRef(chat)!! to others(chat).mapNotNull(::aciOrNull)
    }

    // With several people.

    private suspend fun rings(heard: Heard.Rings) {
        val call = current?.takeIf { it.group == heard.group && it.number == heard.ring && shown.value?.stage == CallStage.INCOMING }
        if (heard.what == Heard.Rings.What.BEGINS) {
            val may = store.read {
                val group = grpQueries.byId(heard.group).executeAsOneOrNull()
                val chat = chatQueries.byGroup(heard.group).executeAsOneOrNull()
                group != null && chat != null && group.standing.isIn && !group.blocked && !chat.request && chat.muted_until <= clock.now()
            }
            if (!may) return
            val ringing = Current(Partner.Group(heard.group), heard.aci, outgoing = false, clock.now()).apply { number = heard.ring }
            if (current != null || others.talking()) return noteRing(ringing, CallResult.MISSED)
            begin(ringing, CallStage.INCOMING, by = store.write { person(heard.aci) })
            aside(ringing, { delay(LONGEST_RING) }) { if (shown.value?.stage == CallStage.INCOMING) stopRinging(ringing) }
            return
        }
        when (heard.what) {
            Heard.Rings.What.ACCEPTED_ELSEWHERE, Heard.Rings.What.DECLINED_ELSEWHERE -> call?.let { finish(it, null) }
            Heard.Rings.What.CANCELLED -> call?.let { stopRinging(it) }
            else -> noteRing(Current(Partner.Group(heard.group), heard.aci, outgoing = false, clock.now()).apply { number = heard.ring }, CallResult.MISSED)
        }
    }

    private suspend fun stopRinging(call: Current) {
        noteRing(call, CallResult.MISSED)
        finish(call, null)
    }

    private suspend fun noteRing(call: Current, result: CallResult) {
        val by = call.aci?.let { store.write { person(it) } }
        noteCall(store, notices, call.partner, by, result, call.number, call.at, clock.now())
        if (result == CallResult.DECLINED) tell(call, accepted = false)
    }

    private suspend fun room(call: Current, heard: Heard) {
        val group = call.group
        when (heard) {
            Heard.WantsProof -> aside(call, { if (group != null) line.proof(group) else line.linkPass(Bytes.ofBase64((call.partner as Partner.Link).key)) }) {
                if (it != null) engine.prove(it) else leaveUnconnected(call)
            }
            // Who may be in a call with a link follows from the link itself.
            Heard.WantsMembers -> if (group != null) aside(call, { line.members(group) }) { engine.members(it) }
            is Heard.Room -> {
                if (heard.connected == Heard.Room.Connected.YES && heard.joined == Heard.Room.Joined.NO && !call.entered) {
                    call.entered = true
                    engine.enter()
                }
                show { shown ->
                    when {
                        heard.connected == Heard.Room.Connected.LOST -> shown.copy(stage = if (shown.since != null) CallStage.RECONNECTING else CallStage.CONNECTING)
                        heard.joined == Heard.Room.Joined.YES -> shown.copy(stage = CallStage.TALKING, since = shown.since ?: clock.now())
                        heard.joined == Heard.Room.Joined.WAITING -> shown.copy(stage = CallStage.WAITING)
                        else -> shown.copy(stage = CallStage.CONNECTING)
                    }
                }
                announce(call)
            }
            is Heard.Speakers -> {
                val people = store.write { heard.all.map { (device, aci, muted) -> Speaker(device, person(aci), muted) } }
                show { it.copy(speakers = people) }
            }
            is Heard.Inside -> {
                call.era = heard.era
                if (group != null) inside(group, heard.era, heard.creator, heard.people)
                if (shown.value?.host == true) {
                    val asking = store.write { heard.waiting.distinct().map { person(it) } }
                    show { it.copy(asking = asking) }
                }
                announce(call, alone = heard.people.none { it != store.read { this[Account.ACI] } })
            }
            is Heard.RoomEnds -> leftRoom(call, heard.why)
            else -> Unit
        }
    }

    /** Without the proof that we belong to the group the server lets nobody in. */
    private suspend fun leaveUnconnected(call: Current) {
        engine.leave()
        finish(call, CallEnd.OFFLINE)
    }

    /** Once in the call, the group is told of it; and if nobody else is there, their phones ring. */
    private suspend fun announce(call: Current, alone: Boolean = false) {
        val group = call.group ?: return
        val era = call.era ?: return
        if (call.told || shown.value?.stage != CallStage.TALKING) return
        call.told = true
        tellGroup(group, era)
        val number = engine.numberOf(era)
        noteCall(store, notices, call.partner, null, if (call.outgoing && alone) CallResult.PLACED else CallResult.ANSWERED, number, call.at, clock.now())
        tell(call, accepted = true, number)
        val size = store.read { others(chatQueries.byGroup(group).executeAsOne().id).size }
        if (alone && call.outgoing && size in 1..MOST_RINGING) engine.ringAll()
    }

    private suspend fun tellGroup(group: String, era: String) {
        val (ref, people) = membersOf(group) ?: return
        aside(null, { post.toGroup(ref, people, GroupCallNews(ref, era), times.next(), How.QUIET) }) {}
    }

    private suspend fun leftRoom(call: Current, why: Heard.Why) {
        val group = call.group
        val era = call.era
        // The others look who is still there.
        if (group != null && era != null && call.told) tellGroup(group, era)
        finish(
            call,
            when (why) {
                Heard.Why.WE_HUNG_UP, Heard.Why.THEY_HUNG_UP -> CallEnd.OVER
                Heard.Why.NOT_LET_IN -> CallEnd.NOT_LET_IN
                Heard.Why.REMOVED -> CallEnd.REMOVED
                Heard.Why.FULL -> CallEnd.FULL
                else -> CallEnd.FAILED
            },
        )
    }

    /** Who is in the call of a group; the first time it is noted in its chat. */
    private suspend fun inside(group: String, era: String?, creator: String?, people: List<String>) {
        if (era == null || people.isEmpty()) return going.update { it - group }
        val rows = store.write { people.map { person(it) } }
        going.update { it + (group to Running(era, rows)) }
        val by = creator?.let { store.write { person(it) } } ?: rows.first()
        val standing = store.read { grpQueries.byId(group).executeAsOneOrNull()?.standing }
        if (standing == Standing.MEMBER || standing == Standing.ADMIN) noteCall(store, notices, Partner.Group(group), by, CallResult.NOTED, engine.numberOf(era), clock.now(), clock.now())
    }

    /** Links to calls, which need the same engine. */
    val links = CallLinks(store, line, clock, worked) { engine.links }

    // What is shown, and what stays.

    private fun begin(call: Current, stage: CallStage, by: Long? = null) {
        current = call
        shown.value = Call(call.partner, call.outgoing, stage, by)
    }

    private inline fun show(change: (Call) -> Call) {
        val call = shown.value ?: return
        if (!call.over) shown.value = change(call)
    }

    /** The call is over. Why is shown for a moment, unless there is nothing to say. */
    private fun finish(call: Current, end: CallEnd?) {
        if (current === call) current = null
        // It may go on without us.
        call.group?.let(::look)
        val last = shown.value ?: return
        if (end == null) {
            shown.value = null
            return
        }
        val over = last.copy(stage = CallStage.ENDED, end = end, speakers = emptyList(), asking = emptyList())
        shown.value = over
        beside.launch {
            delay(if (end == CallEnd.OVER) MOMENT else TO_READ)
            shown.compareAndSet(over, null)
        }
    }

    private suspend fun tell(call: Current, accepted: Boolean, number: Long? = call.number) {
        store.write { todo(Work.Tell(News.Called(number ?: return@write, call.aci.takeIf { call.group == null }, call.group, call.outgoing, accepted, call.at)), clock.now()) }
        worked()
    }

    private companion object {
        const val LONGEST_RING = 60_000L
        const val MOMENT = 1_500L
        const val TO_READ = 4_000L

        /** In larger groups a call does not ring, as in Signal's apps. */
        const val MOST_RINGING = 15
    }
}
