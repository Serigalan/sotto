// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import com.serigalan.sotto.core.Call
import com.serigalan.sotto.core.CallEnd
import com.serigalan.sotto.core.CallStage
import com.serigalan.sotto.core.Partner
import com.serigalan.sotto.device.CallAudio
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.AskingUi
import com.serigalan.sotto.ui.CallUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.RouteUi
import com.serigalan.sotto.ui.SpeakerUi

/** Whom a call is with. */
fun SottoDb.nameOf(partner: Partner, words: Words): String = when (partner) {
    is Partner.Person -> Names(this, words).of(partner.person)
    is Partner.Group -> Names(this, words).chat(null, grpQueries.byId(partner.id).executeAsOneOrNull()?.title)
    is Partner.Link -> callLinkQueries.linkByKey(partner.key).executeAsOneOrNull()?.name.orEmpty().ifEmpty { words.text(R.string.incoming_call_somebody) }
}

/** A call as its page shows it. The [name] was looked up when it began. */
fun SottoDb.callUi(call: Call, name: String, now: Long, routes: CallAudio.Routes, locked: Boolean, words: Words): CallUi {
    val names = Names(this, words)
    val time = call.since?.let { words.times.length(now - it) }
    // One person can be there with several devices, but is only one voice.
    val speakers = call.speakers.map { SpeakerUi(it.device, names.of(it.person), it.muted, canRemove = call.host) }
    return CallUi(
        name = name,
        state = when (call.stage) {
            CallStage.CALLING -> words.text(R.string.calling)
            CallStage.RINGING -> words.text(R.string.ringing)
            CallStage.INCOMING -> call.by?.takeIf { !locked }?.let { words.text(R.string.incoming_group_call, names.short(it)) } ?: words.text(R.string.incoming_call)
            CallStage.CONNECTING -> words.text(R.string.call_connecting)
            CallStage.WAITING -> words.text(R.string.call_waiting)
            CallStage.TALKING -> if (call.several) words.text(R.string.in_call, time.orEmpty(), call.speakers.size + 1) else time.orEmpty()
            CallStage.RECONNECTING -> words.text(R.string.call_reconnecting)
            CallStage.ENDED -> words.ended(call.end ?: CallEnd.OVER, name)
        },
        phase = if (call.over) CallUi.Phase.OVER else if (call.stage == CallStage.INCOMING) CallUi.Phase.INCOMING else CallUi.Phase.ON,
        locked = locked, muted = call.muted, route = routes.chosen?.kind ?: RouteUi.Kind.PHONE,
        manyRoutes = routes.all.any { it.kind == RouteUi.Kind.BLUETOOTH || it.kind == RouteUi.Kind.HEADSET },
        speakers = if (call.several) speakers else null,
        asking = call.asking.firstOrNull()?.let { AskingUi(it, names.of(it), call.asking.size) },
        notice = when (call.stage) {
            CallStage.WAITING -> words.text(R.string.call_waiting_text)
            CallStage.CONNECTING -> words.text(R.string.call_connecting)
            else -> null
        },
    )
}

private fun Words.ended(end: CallEnd, name: String): String = when (end) {
    CallEnd.OVER, CallEnd.ELSEWHERE -> text(R.string.call_over)
    CallEnd.DECLINED -> text(R.string.call_was_declined)
    CallEnd.BUSY -> text(R.string.call_busy)
    CallEnd.NO_ANSWER -> text(R.string.call_no_answer)
    CallEnd.FAILED -> text(R.string.call_failed)
    CallEnd.OFFLINE -> text(R.string.offline)
    CallEnd.NOT_ACCEPTED -> text(R.string.call_not_accepted, name)
    CallEnd.NOT_LET_IN -> text(R.string.call_not_let_in)
    CallEnd.REMOVED -> text(R.string.call_removed)
    CallEnd.FULL -> text(R.string.call_full)
}
