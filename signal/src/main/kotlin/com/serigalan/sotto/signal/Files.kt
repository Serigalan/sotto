// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response

/** Loads files from Signal's file servers. They come as they are kept there, that is, encrypted. */
internal class Files(private val http: Http, private val server: (Int) -> String? = Servers::files) {

    /**
     * Loads the file known as [key] on server [cdn] into [into], going on where an earlier try ended. More than [most]
     * bytes are refused. [progress] hears how much is there and how much there will be, if the server says so.
     */
    suspend fun load(cdn: Int, key: String, into: File, most: Long, progress: (Long, Long) -> Unit = { _, _ -> }): Reply<Unit> {
        val base = server(cdn) ?: return Reply.No(0, "unknown server $cdn")
        val have = if (into.exists()) into.length() else 0
        val request = Request.Builder().url("$base/attachments/${URLEncoder.encode(key, "UTF-8")}")
        if (have > 0) request.header("Range", "bytes=$have-")
        return try {
            val response = http.call(request.build())
            // Nothing beyond what we have: it is complete.
            if (response.code == 416) return response.use { Reply.Ok(Unit) }
            // A server that does not go on where we ask it to starts over.
            val start = if (response.code == 206) have else 0
            response.reply { copy(it, into, start, most, progress) }
        } catch (_: TooLarge) {
            into.delete()
            Reply.No(0, "too large")
        } catch (_: IOException) {
            Reply.Later()
        }
    }

    private class TooLarge : Exception()

    private suspend fun copy(response: Response, into: File, start: Long, most: Long, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val length = response.body.contentLength()
        val whole = if (length >= 0) start + length else -1
        if (whole > most) throw TooLarge()
        val job = currentCoroutineContext()
        FileOutputStream(into, start > 0).use { out ->
            val from = response.body.byteStream()
            val part = ByteArray(64 * 1024)
            var done = start
            while (true) {
                job.ensureActive()
                val read = from.read(part)
                if (read < 0) break
                done += read
                if (done > most) throw TooLarge()
                out.write(part, 0, read)
                progress(done, whole)
            }
        }
    }
}
