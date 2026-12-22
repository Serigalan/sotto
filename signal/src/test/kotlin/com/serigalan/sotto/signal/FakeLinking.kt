// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.net.URLDecoder
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The part of the server that brings a new device and the main one together. It cannot read what they tell each other. */
internal class FakeLinking {
    /** New devices that wait for an answer, by their address. */
    val waiting = HashMap<String, (ByteArray) -> Unit>()

    /** What the device that was linked last is told about its history. */
    var transfer: String? = null

    /** The device that registered with the code last. */
    var linked: Pair<Int, Int>? = null
    var refuse: Int? = null

    private fun ok(text: String = "", status: Int = 200) = Reply.Ok(Raw(status, text.encodeToByteArray(), emptyMap()))

    fun answer(account: FakeSignal.Account, method: String, path: String, json: String?): Reply<Raw> {
        val last = URLDecoder.decode(path.substringAfterLast('/').substringBefore('?'), "UTF-8")
        fun field(name: String) = Json.parseToJsonElement(json!!).jsonObject.getValue(name)
        return when {
            path == "/v1/devices/provisioning/code" -> refuse?.let { Reply.No(it) } ?: ok("""{"verificationCode":"secret code","tokenIdentifier":"to+ken","more":1}""")
            path.startsWith("/v1/provisioning/") -> {
                val device = waiting.remove(last) ?: return Reply.No(404)
                device(Base64.getDecoder().decode(field("body").jsonPrimitive.content))
                ok(status = 204)
            }
            path.startsWith("/v1/devices/wait_for_linked_device/") -> {
                check(last == "to+ken")
                linked?.let { (id, registration) -> ok("""{"id":$id,"name":"x","lastSeen":1,"registrationId":$registration}""") } ?: ok(status = 204)
            }
            path.startsWith("/v1/devices/transfer_archive") -> if (method == "PUT") {
                check(field("destinationDeviceId").jsonPrimitive.content.toInt() == linked!!.first && field("destinationDeviceRegistrationId").jsonPrimitive.content.toInt() == linked!!.second)
                transfer = field("transferArchive").toString()
                ok(status = 204)
            } else transfer?.let { ok(it) } ?: ok(status = 204)
            method == "DELETE" -> {
                account.devices.remove(last.toInt())
                ok(status = 204)
            }
            else -> Reply.No(404)
        }
    }
}
