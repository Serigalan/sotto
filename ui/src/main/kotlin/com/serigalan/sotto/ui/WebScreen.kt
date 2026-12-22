// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.KeyTurnTarget
import com.serigalan.kompakt.kit.Paper

/** A page from the web, or an HTML file someone sent. */
sealed interface WebContent {
    data class Address(val url: String) : WebContent

    /** Shown without scripts and without loading anything, so that opening it tells nobody that it was read. */
    data class Document(val name: String, val html: String) : WebContent
}

/** A web page inside the app. Back goes back a page while there is one, and the volume keys turn it like any other. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(content: WebContent, onBack: () -> Unit, onLink: (String) -> Unit, onOutside: (() -> Unit)?) {
    val start = when (content) {
        is WebContent.Address -> hostOf(content.url)
        is WebContent.Document -> content.name
    }
    var title by remember(content) { mutableStateOf(start) }
    var site by remember(content) { mutableStateOf<String?>(null) }
    var failed by remember(content) { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val back: () -> Unit = {
        val view = web
        if (view != null && view.canGoBack()) view.goBack() else onBack()
    }
    BackHandler(onBack = back)
    KeyTurnTarget { forward -> web?.let { if (forward) it.pageDown(false) else it.pageUp(false) } }
    val actions = if (onOutside == null) emptyList() else listOf(HeaderAction(Glyphs.Forward, stringResource(R.string.open_elsewhere), onClick = onOutside))
    Screen(title, back, site, actions) {
        AndroidView(
            factory = { context ->
                // A phone without Android's web engine gets a line of text instead of a crash.
                val view = runCatching { WebView(context) }.getOrElse {
                    failed = true
                    return@AndroidView android.view.View(context)
                }
                view.settings.apply {
                    allowFileAccess = false
                    allowContentAccess = false
                    setGeolocationEnabled(false)
                    mediaPlaybackRequiresUserGesture = true
                    javaScriptEnabled = content is WebContent.Address
                    domStorageEnabled = content is WebContent.Address
                    blockNetworkLoads = content is WebContent.Document
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val uri = request.url
                        when (uri.scheme?.lowercase()) {
                            "http", "https" -> if (content is WebContent.Address) return false else onLink(uri.toString())
                            // Mail, phone numbers and places belong to the apps for them.
                            "mailto", "tel", "sms", "geo" -> runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        }
                        return true
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        failed = false
                        if (content is WebContent.Address && url != null) title = hostOf(url)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        if (content !is WebContent.Address || url == null) return
                        val host = hostOf(url)
                        val named = view.title?.takeIf { it.isNotBlank() && !url.contains(it) }
                        title = named ?: host
                        site = if (named != null) host else null
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) failed = true
                    }
                }
                when (content) {
                    is WebContent.Address -> view.loadUrl(content.url)
                    is WebContent.Document -> view.loadDataWithBaseURL(null, content.html, "text/html", "utf-8", null)
                }
                view.also { web = it }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { view ->
                if (view is WebView) {
                    view.stopLoading()
                    view.destroy()
                    if (web === view) web = null
                }
            },
        )
        if (failed) Box(Modifier.fillMaxSize().background(Paper)) { EmptyState(stringResource(R.string.page_not_loaded)) }
    }
}

/** The site a link leads to, as the title of a page that has none yet. */
fun hostOf(url: String): String = runCatching { Uri.parse(url).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotBlank() } ?: url
