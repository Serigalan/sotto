// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.calls

import android.content.Context
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.CallEngine
import com.serigalan.sotto.core.CallSignal
import com.serigalan.sotto.core.Heard
import com.serigalan.sotto.core.Heard.Moves.What
import com.serigalan.sotto.core.Heard.Why
import com.serigalan.sotto.core.HttpAnswer
import com.serigalan.sotto.core.LinkEngine
import com.serigalan.sotto.core.Relay
import com.serigalan.sotto.core.Sender
import com.serigalan.sotto.core.Vouched
import java.time.Instant
import java.util.UUID
import org.signal.ringrtc.AudioConfig
import org.signal.ringrtc.CallException
import org.signal.ringrtc.CallId
import org.signal.ringrtc.CallManager
import org.signal.ringrtc.CallManager.CallEndReason
import org.signal.ringrtc.CallManager.CallEvent
import org.signal.ringrtc.CallManager.CallMediaType
import org.signal.ringrtc.CallManager.CallMessageUrgency
import org.signal.ringrtc.CallManager.HangupType
import org.signal.ringrtc.CallManager.RingUpdate
import org.signal.ringrtc.CallSummary
import org.signal.ringrtc.CameraControl
import org.signal.ringrtc.GroupCall
import org.signal.ringrtc.HttpHeader
import org.signal.ringrtc.NetworkRoute
import org.signal.ringrtc.Remote
import org.signal.ringrtc.VideoConfig
import org.webrtc.CapturerObserver
import org.webrtc.PeerConnection
import org.webrtc.VideoSink

/**
 * Signal's library for calls, as the core wants to see it. Only sound is sent and received: pictures would be of little
 * use on E Ink. [number] tells which device of the account this is; that changes when it becomes the main one.
 */
class RingRtc(context: Context, self: String, private val number: () -> Int, private val report: (Heard) -> Unit) : CallEngine {

    /** Someone at the other end. */
    private class Peer(val aci: String) : Remote {
        override fun recipientEquals(other: Remote) = other is Peer && other.aci == aci
    }

    private val Remote.aci get() = (this as Peer).aci
    private val device get() = number()
    private val manager: CallManager

    init {
        prepare(context)
        manager = checkNotNull(CallManager.createCallManager(Reports(), null, AudioConfig()))
        manager.setSelfUuid(UUID.fromString(self))
    }

    private val rooms = Rooms(manager, report)

    override fun call(aci: String) = manager.call(Peer(aci), CallMediaType.AUDIO_CALL, device)

    override fun proceed(call: Long, relays: List<Relay>) = manager.proceed(
        CallId(call), NoPictures, NoPictures, NoPictures, relays.flatMap(::servers), false, CallManager.DataMode.NORMAL, null, VideoConfig(), null, false, false, null,
    )

    private fun servers(relay: Relay): List<PeerConnection.IceServer> = relay.urls.map { url ->
        val server = PeerConnection.IceServer.builder(url)
        // The others only tell a phone how it is seen from outside, and let anybody ask.
        if (url.startsWith("turn")) {
            server.setUsername(relay.user).setPassword(relay.password)
            relay.host?.let(server::setHostname)
        }
        server.createIceServer()
    }

    override fun signal(from: Sender, signal: CallSignal, age: Long, theirKey: Bytes, ourKey: Bytes) {
        val call = CallId(signal.callId)
        val peer = Peer(from.aci)
        val data = signal.data?.array ?: ByteArray(0)
        when (signal.kind) {
            CallSignal.Kind.OFFER -> manager.receivedOffer(call, peer, from.device, data, age, if (signal.video) CallMediaType.VIDEO_CALL else CallMediaType.AUDIO_CALL, device, theirKey.array, ourKey.array)
            CallSignal.Kind.ANSWER -> manager.receivedAnswer(call, peer, from.device, data, theirKey.array, ourKey.array)
            CallSignal.Kind.ICE -> manager.receivedIceCandidates(call, peer, from.device, listOf(data))
            CallSignal.Kind.HANGUP -> manager.receivedHangup(call, peer, from.device, HangupType.entries[signal.hangup.ordinal], signal.device ?: 0)
            CallSignal.Kind.BUSY -> manager.receivedBusy(call, peer, from.device)
            CallSignal.Kind.OPAQUE -> message(from, Bytes(data), age)
        }
    }

    override fun handedOver(call: Long, done: Boolean) = if (done) manager.messageSent(CallId(call)) else manager.messageSendFailure(CallId(call))
    override fun accept(call: Long) = manager.acceptCall(CallId(call))
    override fun drop(call: Long) = manager.drop(CallId(call))
    override fun hangUp() = manager.hangup()
    override fun mute(on: Boolean) = manager.setAudioEnable(!on)
    override fun message(from: Sender, data: Bytes, age: Long) = manager.receivedCallMessage(UUID.fromString(from.aci), from.device, device, data.array, age, null)
    override fun answered(request: Long, answer: HttpAnswer?) = if (answer != null) manager.receivedHttpResponse(request, answer.status, answer.body) else manager.httpRequestFailed(request)

    override fun open(group: String) = rooms.open(group)
    override fun enter() = rooms.enter()
    override fun prove(proof: Bytes) = rooms.prove(proof)
    override fun members(members: List<Pair<String, Bytes>>) = rooms.members(members)
    override fun muteThere(on: Boolean) = rooms.mute(on)
    override fun ringAll() = rooms.ringAll()
    override fun leave() = rooms.leave()
    override fun declineRing(group: String, ring: Long) = manager.cancelGroupRing(Bytes.ofBase64(group).array, ring, CallManager.RingCancelReason.DeclinedByUser)
    override fun peek(group: String, proof: Bytes, members: List<Pair<String, Bytes>>) = rooms.peek(group, proof, members)
    override fun numberOf(era: String): Long = CallId.fromEra(era).longValue()
    override fun openLink(key: Bytes, admin: Bytes?, pass: Bytes, endorser: Bytes) = rooms.openLink(key, admin, pass, endorser)
    override fun admit(aci: String, yes: Boolean) = rooms.admit(aci, yes)
    override fun remove(device: Long) = rooms.remove(device)
    override val links: LinkEngine = Links(manager)

    /** What the library reports. It comes on threads of its own and is only handed on. */
    private inner class Reports : CallManager.Observer {
        override fun onStartCall(remote: Remote, call: CallId, outgoing: Boolean, media: CallMediaType) = report(Heard.Starts(remote.aci, call.longValue(), outgoing))

        override fun onCallEvent(remote: Remote, event: CallEvent) {
            val what = when (event) {
                CallEvent.REMOTE_RINGING -> What.RINGS_THERE
                CallEvent.LOCAL_RINGING -> What.RINGS_HERE
                CallEvent.LOCAL_CONNECTED, CallEvent.REMOTE_CONNECTED -> What.CONNECTED
                CallEvent.RECONNECTING -> What.LOST
                CallEvent.RECONNECTED -> What.BACK
                CallEvent.RECEIVED_OFFER_EXPIRED, CallEvent.RECEIVED_OFFER_WHILE_ACTIVE, CallEvent.RECEIVED_OFFER_WITH_GLARE -> What.MISSED
                else -> return
            }
            report(Heard.Moves(remote.aci, what))
        }

        override fun onCallEnded(remote: Remote, reason: CallEndReason, summary: CallSummary) = report(Heard.Ends(remote.aci, reason.why()))
        override fun onSendOffer(call: CallId, remote: Remote, to: Int, all: Boolean, data: ByteArray, media: CallMediaType) = send(call, remote, to, all, listOf(signal(CallSignal.Kind.OFFER, call, data)))
        override fun onSendAnswer(call: CallId, remote: Remote, to: Int, all: Boolean, data: ByteArray) = send(call, remote, to, all, listOf(signal(CallSignal.Kind.ANSWER, call, data)))
        override fun onSendIceCandidates(call: CallId, remote: Remote, to: Int, all: Boolean, data: List<ByteArray>) = send(call, remote, to, all, data.map { signal(CallSignal.Kind.ICE, call, it) })

        override fun onSendHangup(call: CallId, remote: Remote, to: Int, all: Boolean, type: HangupType, device: Int) =
            send(call, remote, to, all, listOf(CallSignal(CallSignal.Kind.HANGUP, call.longValue(), hangup = CallSignal.Hangup.entries[type.ordinal], device = device.takeIf { it != 0 })))

        override fun onSendBusy(call: CallId, remote: Remote, to: Int, all: Boolean) = send(call, remote, to, all, listOf(CallSignal(CallSignal.Kind.BUSY, call.longValue())))

        private fun signal(kind: CallSignal.Kind, call: CallId, data: ByteArray) = CallSignal(kind, call.longValue(), Bytes(data))
        private fun send(call: CallId, remote: Remote, to: Int, all: Boolean, signals: List<CallSignal>) = report(Heard.Sends(remote.aci, call.longValue(), signals, to.takeIf { !all }))

        override fun onSendCallMessage(to: UUID, data: ByteArray, urgency: CallMessageUrgency) = report(Heard.Says(to.toString(), null, Bytes(data), urgency.urgent))

        override fun onSendCallMessageToGroup(group: ByteArray, data: ByteArray, urgency: CallMessageUrgency, only: List<UUID>) =
            report(Heard.Says(null, Bytes(group).base64(), Bytes(data), urgency.urgent, only.map { it.toString() }))

        override fun onSendCallMessageToAdhocGroup(data: ByteArray, urgency: CallMessageUrgency, until: Instant, people: Map<UUID, ByteArray>) =
            report(Heard.Says(null, null, Bytes(data), urgency.urgent, vouched = Vouched(until.toEpochMilli(), people.entries.associate { (id, word) -> id.toString() to Bytes(word) })))

        override fun onSendHttpRequest(request: Long, url: String, method: CallManager.HttpMethod, headers: List<HttpHeader>?, body: ByteArray?) =
            report(Heard.Asks(request, method.name, url, headers.orEmpty().map { it.name to it.value }, body))

        override fun onGroupCallRingUpdate(group: ByteArray, ring: Long, sender: UUID, update: RingUpdate, sent: Long?) {
            val what = when (update) {
                RingUpdate.REQUESTED -> Heard.Rings.What.BEGINS
                RingUpdate.EXPIRED_REQUEST -> Heard.Rings.What.TOO_LATE
                RingUpdate.ACCEPTED_ON_ANOTHER_DEVICE -> Heard.Rings.What.ACCEPTED_ELSEWHERE
                RingUpdate.DECLINED_ON_ANOTHER_DEVICE, RingUpdate.BUSY_ON_ANOTHER_DEVICE -> Heard.Rings.What.DECLINED_ELSEWHERE
                RingUpdate.BUSY_LOCALLY -> Heard.Rings.What.WHILE_BUSY
                RingUpdate.CANCELLED_BY_RINGER -> Heard.Rings.What.CANCELLED
            }
            report(Heard.Rings(Bytes(group).base64(), ring, sender.toString(), what))
        }

        override fun onNetworkRouteChanged(remote: Remote, route: NetworkRoute) = Unit
        override fun onAudioLevels(remote: Remote, ours: Int, theirs: Int) = Unit
        override fun onLowBandwidthForVideo(remote: Remote, recovered: Boolean) = Unit
        override fun onCallConcluded(remote: Remote?) = Unit
    }

    private companion object {
        private var prepared = false

        /** Loads the library, once in the life of the app. What it writes down stays out of the phone's log. */
        @Synchronized
        fun prepare(context: Context) {
            if (prepared) return
            CallManager.initialize(context.applicationContext, Quiet, emptyMap())
            prepared = true
        }
    }
}

private val CallMessageUrgency.urgent get() = this == CallMessageUrgency.HANDLE_IMMEDIATELY

internal fun CallEndReason.why(): Why = when (this) {
    CallEndReason.LOCAL_HANGUP, CallEndReason.DEVICE_EXPLICITLY_DISCONNECTED, CallEndReason.APP_DROPPED_CALL -> Why.WE_HUNG_UP
    CallEndReason.REMOTE_HANGUP, CallEndReason.SERVER_EXPLICITLY_DISCONNECTED -> Why.THEY_HUNG_UP
    CallEndReason.REMOTE_HANGUP_NEED_PERMISSION -> Why.NOT_ACCEPTED
    CallEndReason.REMOTE_HANGUP_ACCEPTED -> Why.ACCEPTED_ELSEWHERE
    CallEndReason.REMOTE_HANGUP_DECLINED, CallEndReason.REMOTE_HANGUP_BUSY -> Why.DECLINED_ELSEWHERE
    CallEndReason.REMOTE_BUSY -> Why.BUSY
    CallEndReason.TIMEOUT -> Why.TIMEOUT
    CallEndReason.DENIED_REQUEST_TO_JOIN_CALL -> Why.NOT_LET_IN
    CallEndReason.REMOVED_FROM_CALL -> Why.REMOVED
    CallEndReason.HAS_MAX_DEVICES -> Why.FULL
    else -> Why.FAILED
}

/** Neither camera nor display takes part in a call. */
private object NoPictures : VideoSink, CameraControl {
    override fun onFrame(frame: org.webrtc.VideoFrame) = Unit
    override fun hasCapturer() = false
    override fun initCapturer(observer: CapturerObserver) = Unit
    override fun setEnabled(on: Boolean) = Unit
    override fun flip() = Unit
    override fun setOrientation(degrees: Int?) = Unit
}

/** The library writes down a lot, and some of it tells who calls whom. Only what went wrong is kept. */
private object Quiet : org.signal.ringrtc.Log.Logger {
    override fun v(tag: String, text: String?, error: Throwable?) = Unit
    override fun d(tag: String, text: String?, error: Throwable?) = Unit
    override fun i(tag: String, text: String?, error: Throwable?) = Unit
    override fun w(tag: String, text: String?, error: Throwable?) = Unit

    override fun e(tag: String, text: String?, error: Throwable?) {
        if (error != null && error !is CallException) android.util.Log.e("SottoCalls", tag, error)
    }
}
