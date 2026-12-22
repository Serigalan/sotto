// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import okio.ByteString

/** Signal's file servers, both kinds of them: one takes a file at once, the other names an address for it first. */
internal class FakeFiles {
    val kept = ConcurrentHashMap<String, ByteString>()

    /** Which kind the next file goes to. */
    var cdn = 3
    private val count = AtomicInteger()
    private val web = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val what = request.url.pathSegments.first()
                val key = request.url.pathSegments.last()
                fun ok(code: Int) = MockResponse(code = code)
                return when (request.method + " " + what) {
                    "GET attachments" -> kept[key]?.let { MockResponse.Builder().body(Buffer().write(it)).build() } ?: ok(404)
                    // Only for whoever shows what the backup server gave them, and in parts if they like.
                    "GET backups" -> kept[key]?.takeIf { request.headers["reading"] == key }?.let {
                        val range = request.headers["Range"]?.removePrefix("bytes=")?.split('-')?.map(String::toIntOrNull) ?: return MockResponse.Builder().body(Buffer().write(it)).build()
                        MockResponse.Builder().code(206).body(Buffer().write(it.substring(range[0]!!, minOf(it.size, (range[1] ?: it.size) + 1)))).build()
                    } ?: ok(404)
                    "POST all" -> {
                        check(request.headers["Tus-Resumable"] == "1.0.0" && request.headers["Upload-Length"] == request.bodySize.toString() && request.headers["ticket"] == key)
                        kept[key] = request.body!!
                        ok(201)
                    }
                    "POST begin" -> MockResponse.Builder().code(201).setHeader("Location", "$address/rest/$key").build()
                    "PUT rest" -> {
                        check(request.headers["Content-Range"] == "bytes 0-${request.bodySize - 1}/${request.bodySize}")
                        kept[key] = request.body!!
                        ok(200)
                    }
                    else -> ok(400)
                }
            }
        }
        start()
    }
    val address: String get() = web.url("/").toString().removeSuffix("/")

    fun place(key: String = "file${count.incrementAndGet()}"): UploadPlace {
        return UploadPlace(cdn, key, "$address/${if (cdn == 3) "all" else "begin"}/$key", mapOf("ticket" to key))
    }
}
