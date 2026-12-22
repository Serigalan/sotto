// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.io.IOException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.Duration
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Plain HTTPS to those of Signal's servers that libsignal does not talk to: the ones for groups, the account's
 * storage and files. They are recognised by Signal's own certificate and by no other.
 */
internal class Http(private val userAgent: String, client: OkHttpClient = pinned()) {
    private val client = client.newBuilder()
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).header("X-Signal-Agent", "OWA").build()) }
        .build()

    /** The answer, whatever its status; the caller closes it. Fails with an [IOException] without a connection. */
    suspend fun call(request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) = continuation.resume(response) { _, late, _ -> late.close() }
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
        })
    }

    companion object {
        fun pinned(): OkHttpClient {
            val certificate = Http::class.java.getResourceAsStream("/signal-root.cer").use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("signal", certificate)
            }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }.trustManagers.filterIsInstance<X509TrustManager>().single()
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            return OkHttpClient.Builder()
                .sslSocketFactory(context.socketFactory, trust)
                .connectTimeout(Duration.ofSeconds(30)).readTimeout(Duration.ofSeconds(60)).writeTimeout(Duration.ofSeconds(60))
                .build()
        }
    }
}

/** Sorts an answer the way every request is sorted: worked, try later, or refused. */
internal inline fun <T> Response.reply(read: (Response) -> T): Reply<T> = use {
    when (it.code) {
        in 200..299 -> Reply.Ok(read(it))
        429 -> Reply.Later(it.header("Retry-After")?.toLongOrNull()?.times(1000))
        in 500..599 -> Reply.Later()
        else -> Reply.No(it.code)
    }
}
