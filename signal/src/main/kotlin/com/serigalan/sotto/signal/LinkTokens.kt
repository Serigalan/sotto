// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import java.lang.reflect.Method
import java.time.Instant
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.calllinks.CallLinkSecretParams
import org.signal.libsignal.zkgroup.groupsend.GroupSendEndorsement
import org.signal.libsignal.zkgroup.groupsend.GroupSendFullToken

/**
 * Makes Signal's word for someone in a call with a link into what the chat server takes in place of knowing who we are.
 * For groups libsignal has a method for this; for links it has one only among its inner workings, so it is looked up by
 * name. Should it be gone one day, those people are written to openly.
 */
internal object LinkTokens {
    private val convert: Method? = try {
        Class.forName("org.signal.libsignal.internal.Native").getMethod("GroupSendEndorsement_CallLinkParams_ToToken", ByteArray::class.java, ByteArray::class.java)
    } catch (_: ReflectiveOperationException) {
        null
    }

    fun of(word: Bytes, link: CallLinkSecretParams, until: Long): GroupSendFullToken? = try {
        (convert?.invoke(null, word.array, link.serialize()) as? ByteArray)?.let { GroupSendEndorsement.Token(it).toFullToken(Instant.ofEpochMilli(until)) }
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: InvalidInputException) {
        null
    }
}
