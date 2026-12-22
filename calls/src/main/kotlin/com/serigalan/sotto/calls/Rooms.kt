// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.calls

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Heard
import com.serigalan.sotto.core.Heard.Room.Connected
import com.serigalan.sotto.core.Heard.Room.Joined
import java.util.UUID
import org.signal.ringrtc.CallLinkRootKey
import org.signal.ringrtc.CallManager
import org.signal.ringrtc.CallManager.CallEndReason
import org.signal.ringrtc.CallSummary
import org.signal.ringrtc.GroupCall

/** Calls of several people, which meet at a server of Signal's. It passes on what it cannot listen to. */
internal class Rooms(private val manager: CallManager, private val report: (Heard) -> Unit) {
    @Volatile private var room: GroupCall? = null

    fun open(group: String) = begin(manager.createGroupCall(Bytes.ofBase64(group).array, SERVER, ByteArray(0), null, null, null, Reports()))

    fun openLink(key: Bytes, admin: Bytes?, pass: Bytes, endorser: Bytes) =
        begin(manager.createCallLinkCall(SERVER, endorser.array, pass.array, CallLinkRootKey(key.array), admin?.array, ByteArray(0), null, null, null, Reports()))

    fun admit(aci: String, yes: Boolean) = UUID.fromString(aci).let { if (yes) room?.approveUser(it) else room?.denyUser(it) } ?: Unit
    fun remove(device: Long) = room?.removeClient(device) ?: Unit

    private fun begin(call: GroupCall?) {
        val new = checkNotNull(call) { "no call" }
        room = new
        new.setOutgoingAudioMuted(false)
        new.setOutgoingVideoMuted(true, false)
        new.connect()
    }

    fun enter() = room?.join() ?: Unit
    fun prove(proof: Bytes) = room?.setMembershipProof(proof.array) ?: Unit
    fun members(members: List<Pair<String, Bytes>>) = room?.setGroupMembers(info(members)) ?: Unit
    fun mute(on: Boolean) = room?.setOutgoingAudioMuted(on) ?: Unit
    fun ringAll() = room?.ringAll() ?: Unit
    fun leave() = room?.disconnect() ?: Unit

    private fun info(members: List<Pair<String, Bytes>>) = members.map { (aci, name) -> GroupCall.GroupMemberInfo(UUID.fromString(aci), name.array) }

    fun peek(group: String, proof: Bytes, members: List<Pair<String, Bytes>>) = manager.peekGroupCall(SERVER, proof.array, info(members)) { seen ->
        report(Heard.Peeked(group, seen?.eraId, seen?.creator?.toString(), seen?.joinedMembers.orEmpty().map { it.toString() }))
    }

    private inner class Reports : GroupCall.Observer {
        /** The devices whose pictures were declined already. */
        private var declined = emptySet<Long>()

        /** A call that was left may still report something while another one begins. */
        private fun tell(call: GroupCall, heard: Heard) {
            if (call === room) report(heard)
        }

        override fun requestMembershipProof(call: GroupCall) = tell(call, Heard.WantsProof)
        override fun requestGroupMembers(call: GroupCall) = tell(call, Heard.WantsMembers)

        override fun onLocalDeviceStateChanged(call: GroupCall) {
            val now = call.localDeviceState
            val connected = when (now.connectionState) {
                GroupCall.ConnectionState.NOT_CONNECTED -> Connected.NO
                GroupCall.ConnectionState.CONNECTING -> Connected.SOON
                GroupCall.ConnectionState.CONNECTED -> Connected.YES
                GroupCall.ConnectionState.RECONNECTING -> Connected.LOST
            }
            val joined = when (now.joinState) {
                GroupCall.JoinState.NOT_JOINED -> Joined.NO
                GroupCall.JoinState.JOINING -> Joined.SOON
                GroupCall.JoinState.PENDING -> Joined.WAITING
                GroupCall.JoinState.JOINED -> Joined.YES
            }
            tell(call, Heard.Room(connected, joined))
        }

        override fun onRemoteDeviceStatesChanged(call: GroupCall) {
            val devices = call.remoteDeviceStates
            val all = (0 until devices.size()).map { devices.valueAt(it) }
            // Pictures are declined, which saves most of what a call would load.
            val new = all.map { it.demuxId }.toSet()
            if (new != declined) {
                declined = new
                call.requestVideo(new.map { GroupCall.VideoRequest(it, 0, 0, null) }, 0)
            }
            tell(call, Heard.Speakers(all.sortedBy { it.addedTime }.map { Triple(it.demuxId, it.userId.toString(), it.audioMuted == true) }))
        }

        override fun onPeekChanged(call: GroupCall) {
            val seen = call.peekInfo ?: return
            tell(call, Heard.Inside(seen.eraId, seen.creator?.toString(), seen.joinedMembers.map { it.toString() }, seen.pendingUsers.map { it.toString() }))
        }

        override fun onEnded(call: GroupCall, reason: CallEndReason, summary: CallSummary) {
            tell(call, Heard.RoomEnds(reason.why()))
            // The library frees the call itself after this.
            if (call === room) room = null
        }

        override fun onSpeakingNotification(call: GroupCall, event: GroupCall.SpeechEvent) = Unit
        override fun onAudioLevels(call: GroupCall) = Unit
        override fun onLowBandwidthForVideo(call: GroupCall, recovered: Boolean) = Unit
        override fun onReactions(call: GroupCall, reactions: List<GroupCall.Reaction>) = Unit
        override fun onRaisedHands(call: GroupCall, hands: List<Long>) = Unit
        override fun onRemoteMuteRequest(call: GroupCall, by: Long) = Unit
        override fun onObservedRemoteMute(call: GroupCall, by: Long, whom: Long) = Unit
    }

    companion object {
        const val SERVER = "https://sfu.voip.signal.org"
    }
}
