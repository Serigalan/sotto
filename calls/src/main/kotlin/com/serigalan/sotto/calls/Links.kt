// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.calls

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.LinkAnswer
import com.serigalan.sotto.core.LinkEngine
import com.serigalan.sotto.core.LinkState
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import org.signal.ringrtc.CallException
import org.signal.ringrtc.CallLinkRootKey
import org.signal.ringrtc.CallLinkState
import org.signal.ringrtc.CallLinkState.Restrictions
import org.signal.ringrtc.CallManager
import org.signal.ringrtc.CallManager.HttpResult
import org.signal.ringrtc.CallManager.ResponseHandler

/** Links to calls. What the server knows of them is encrypted with the key in the link. */
internal class Links(private val manager: CallManager) : LinkEngine {
    override fun newKey() = Bytes(CallLinkRootKey.generate().keyBytes)
    override fun newAdminKey() = Bytes(CallLinkRootKey.generateAdminPasskey())
    override fun roomOf(key: Bytes) = Bytes(root(key).deriveRoomId())
    override fun write(key: Bytes): String = root(key).toUnredactedString()

    override fun parse(text: String): Bytes? = try {
        Bytes(CallLinkRootKey(text).keyBytes)
    } catch (_: CallException) {
        null
    }

    private fun root(key: Bytes) = CallLinkRootKey(key.array)
    private fun asking(asks: Boolean) = if (asks) Restrictions.ADMIN_APPROVAL else Restrictions.NONE

    /** Waits for the answer to a request. */
    private suspend fun <T> answer(request: (ResponseHandler<HttpResult<T>>) -> Unit): HttpResult<T> =
        suspendCancellableCoroutine { waiting -> request { waiting.resume(it) } }

    private suspend fun state(request: (ResponseHandler<HttpResult<CallLinkState>>) -> Unit): LinkAnswer {
        val answer = answer(request)
        val state = answer.value
        return when {
            answer.isSuccess && state != null && !state.hasBeenRevoked() -> LinkAnswer.Is(LinkState(state.name.orEmpty(), state.restrictions == Restrictions.ADMIN_APPROVAL, state.expiration.toEpochMilli()))
            answer.isSuccess || answer.status.toInt() == 404 -> LinkAnswer.Not.THERE
            answer.status.toInt() in 401..403 -> LinkAnswer.Not.ALLOWED
            else -> LinkAnswer.Not.FAILED
        }
    }

    override suspend fun read(key: Bytes, pass: Bytes) = state { manager.readCallLink(Rooms.SERVER, pass.array, root(key), it) }

    override suspend fun create(key: Bytes, admin: Bytes, ticket: Pair<Bytes, Bytes>, asks: Boolean) =
        state { manager.createCallLink(Rooms.SERVER, ticket.first.array, root(key), admin.array, ticket.second.array, asking(asks), it) }

    override suspend fun rename(key: Bytes, admin: Bytes, pass: Bytes, name: String) = state { manager.updateCallLinkName(Rooms.SERVER, pass.array, root(key), admin.array, name, it) }
    override suspend fun setAsks(key: Bytes, admin: Bytes, pass: Bytes, asks: Boolean) = state { manager.updateCallLinkRestrictions(Rooms.SERVER, pass.array, root(key), admin.array, asking(asks), it) }

    override suspend fun delete(key: Bytes, admin: Bytes, pass: Bytes): Boolean = answer { manager.deleteCallLink(Rooms.SERVER, pass.array, root(key), admin.array, it) }.run { isSuccess || status.toInt() == 404 }

    override suspend fun count(key: Bytes, pass: Bytes): Int? = answer { manager.peekCallLinkCall(Rooms.SERVER, pass.array, root(key), it) }.value?.joinedMembers?.distinct()?.size
}
