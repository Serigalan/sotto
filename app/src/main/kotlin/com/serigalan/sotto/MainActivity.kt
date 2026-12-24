// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.serigalan.kompakt.kit.AppFrame
import com.serigalan.kompakt.kit.KompaktTheme
import com.serigalan.kompakt.kit.LocalOverlays
import com.serigalan.kompakt.kit.PageKeys
import com.serigalan.kompakt.kit.VolumeKeys
import com.serigalan.sotto.device.app
import com.serigalan.sotto.ui.CallStrip
import com.serigalan.sotto.ui.CallUi
import com.serigalan.sotto.ui.LocalPictures
import com.serigalan.sotto.ui.LostScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The only activity. What it shows belongs to [Nav] and stays when Android makes a new activity. */
class MainActivity : ComponentActivity() {
    private val parts get() = (app.opening.value as? App.Opening.Done)?.parts

    /** The volume keys turn pages, but for a voice note, also one that still waits to be heard, they are for the volume. */
    private val keys = PageKeys(this) { parts?.takeIf { it.player.playing.value == null }?.choices?.value?.keys ?: VolumeKeys.OFF }

    override fun onCreate(savedInstanceState: Bundle?) {
        val white = SystemBarStyle.light(Color.WHITE, Color.BLACK)
        enableEdgeToEdge(white, white)
        super.onCreate(savedInstanceState)
        drawOnceReady()
        setContent { KompaktTheme { AppFrame { Content() } } }
        keys.install()
        if (savedInstanceState == null) follow(intent)
    }

    @Composable
    private fun Content() {
        when (val opening = app.opening.collectAsStateWithLifecycle().value) {
            App.Opening.Under -> Unit
            App.Opening.Failed -> LostScreen(app::startOver)
            is App.Opening.Done -> CompositionLocalProvider(LocalPictures provides opening.parts.pictures) { Pages(opening.parts.nav) }
        }
    }

    @Composable
    private fun Pages(nav: Nav) {
        val holder = rememberSaveableStateHolder()
        val page = nav.top
        BackHandler { if (!nav.back()) moveTaskToBack(true) }
        Column {
            CallAbove()
            Box(Modifier.weight(1f)) {
                key(page.id) {
                    // Where a list was stays known while another page covers it, and is forgotten with the page.
                    holder.SaveableStateProvider(page.id) { page.Show() }
                    DisposableEffect(Unit) { onDispose { if (page !in nav.all) holder.removeState(page.id) } }
                }
            }
        }
        LaunchedEffect(page.id) { keys.hold() }
        val overlays = LocalOverlays.current
        LaunchedEffect(nav) { nav.said.collect { overlays.tell(it.text, it.action, onAction = it.act) } }
    }

    /** The call that goes on while something else is on the display. */
    @Composable
    private fun CallAbove() {
        val parts = parts ?: return
        val call by remember { parts.callUi { false } }.collectAsStateWithLifecycle(null)
        val now = call?.takeIf { it.phase == CallUi.Phase.ON } ?: return
        CallStrip(now.name, now.state) { startActivity(CallActivity.open(this)) }
    }

    /** Leaves the display as it is until the first page can be drawn, so that e-ink draws once instead of twice. */
    private fun drawOnceReady() {
        val content = window.decorView
        var ready = false
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (ready) content.viewTreeObserver.removeOnPreDrawListener(this)
                return ready
            }
        })
        lifecycleScope.launch {
            val opening = app.opening.first { it != App.Opening.Under }
            if (opening is App.Opening.Done) withTimeoutOrNull(1_500) { opening.parts.nav.top.ready() }
            ready = true
            content.invalidate()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    /** Goes where a notification leads to. */
    private fun follow(intent: Intent) {
        val chat = intent.getLongExtra(CHAT, -1)
        if (chat < 0) return
        lifecycleScope.launch {
            val opening = app.opening.first { it != App.Opening.Under }
            if (opening is App.Opening.Done) opening.parts.nav.openChat(chat)
        }
    }

    override fun onStart() {
        super.onStart()
        app.inView.value = true
        // Android may have refused to start the service while the app was not in view.
        parts?.resume()
    }

    override fun onStop() {
        app.inView.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        keys.hold()
    }

    @SuppressLint("RestrictedApi") // Of the activity itself, not of AndroidX.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = keys.dispatch(event) || super.dispatchKeyEvent(event)

    companion object {
        private const val CHAT = "chat"

        fun toChat(context: Context, chat: Long): Intent = Intent(context, MainActivity::class.java).putExtra(CHAT, chat)
    }
}
