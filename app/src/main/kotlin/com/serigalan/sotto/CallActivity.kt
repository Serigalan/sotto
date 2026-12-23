// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.serigalan.kompakt.kit.AppFrame
import com.serigalan.kompakt.kit.KompaktTheme
import com.serigalan.kompakt.kit.LocalOverlays
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.core.Call
import com.serigalan.sotto.core.CallStage
import com.serigalan.sotto.device.CallService
import com.serigalan.sotto.device.app
import com.serigalan.sotto.ui.CallActions
import com.serigalan.sotto.ui.CallScreen
import com.serigalan.sotto.ui.CallUi
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.RouteUi
import com.serigalan.sotto.ui.RoutesScreen
import com.serigalan.sotto.ui.Shown
import com.serigalan.sotto.ui.SpeakerUi
import com.serigalan.sotto.words.callUi
import com.serigalan.sotto.words.nameOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The call, on a page of its own that also shows while the phone is locked. That is why it is no page of [MainActivity]:
 * from here nobody gets to the chats without unlocking the phone.
 */
class CallActivity : ComponentActivity() {
    private val parts get() = (app.opening.value as? App.Opening.Done)?.parts
    private val locked get() = getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private val refused = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { may ->
        if (may) parts?.calling?.accept() else refused.tryEmit(Unit)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val white = SystemBarStyle.light(Color.WHITE, Color.BLACK)
        enableEdgeToEdge(white, white)
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val parts = parts ?: return finish()
        setContent { KompaktTheme { AppFrame { Content(parts) } } }
        lifecycleScope.launch {
            // The page may be there a moment before the call is.
            withTimeoutOrNull(5_000) { parts.calling.call.first { it != null } } ?: return@launch finish()
            follow(intent)
            parts.calling.call.first { it == null }
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        if (intent.action == ACCEPT) accept()
    }

    private fun accept() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) parts?.calling?.accept() else microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    /** Back to the chats, while the call goes on. */
    private fun leave() {
        if (parts?.calling?.call?.value?.stage == CallStage.INCOMING) return
        if (!locked) startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    @Composable
    private fun Content(parts: Parts) {
        val ui by remember { parts.callUi { locked } }.collectAsStateWithLifecycle(null)
        val routes by parts.sound.routes.collectAsStateWithLifecycle()
        var choosing by remember { mutableStateOf(false) }
        val overlays = LocalOverlays.current
        val ask = rememberAsk()
        LaunchedEffect(Unit) { refused.collect { overlays.tell(parts.words.text(R.string.call_needs_microphone)) } }
        BackHandler { if (choosing) choosing = false else leave() }
        val now = ui ?: return
        LaunchedEffect(now.phase) {
            // Whoever is to answer has to see it; later the display may go off.
            if (now.phase == CallUi.Phase.INCOMING) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (now.phase == CallUi.Phase.ON) CallService.start(this@CallActivity, now.name)
        }
        if (choosing && now.phase == CallUi.Phase.ON) return RoutesScreen(routes.all, routes.chosen?.id, { choosing = false }) {
            parts.sound.choose(it)
            choosing = false
        }
        CallScreen(now, object : CallActions() {
            override fun back() = leave()
            override fun accept() = this@CallActivity.accept()
            override fun hangUp() = parts.calling.hangUp()
            override fun mute(on: Boolean) = parts.calling.mute(on)
            override fun admit(person: Long, yes: Boolean) = parts.calling.admit(person, yes)
            override fun remove(speaker: SpeakerUi) = ask(parts.words.text(R.string.ask_remove, speaker.name), parts.words.text(R.string.remove)) { parts.calling.remove(speaker.device) }
            override fun speaker(on: Boolean) = parts.sound.loud(on)
            override fun routes() {
                choosing = true
            }
        })
    }

    /** While it rings, the keys for the volume only stop that. */
    @SuppressLint("RestrictedApi") // Of the activity itself, not of AndroidX.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val volume = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (!volume || parts?.calling?.call?.value?.stage != CallStage.INCOMING) return super.dispatchKeyEvent(event)
        parts?.ringing?.silence()
        return true
    }

    companion object {
        private const val ACCEPT = "accept"

        fun open(context: Context): Intent = Intent(context, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun accept(context: Context): Intent = open(context).setAction(ACCEPT)
    }
}

/** The call as it is shown, with its time running; null while there is none. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Parts.callUi(locked: () -> Boolean): Flow<CallUi?> = calling.call.distinctUntilChangedBy { it?.partner }.flatMapLatest { first ->
    if (first == null) return@flatMapLatest flow { emit(null) }
    val name = title(first, locked())
    combine(calling.call, sound.routes, seconds(calling.call.map { it?.since != null && !it.over })) { call, routes, _ ->
        call?.let { store.read { callUi(it, name, app.clock.now(), routes, locked(), words) } }
    }
}

/** Whoever can see the locked phone does not learn who calls, if the user wants it so. */
private suspend fun Parts.title(call: Call, locked: Boolean): String {
    val hidden = locked && choices.value.alert(if (call.several) NotifyKind.GROUP_CALLS else NotifyKind.CALLS).shown == Shown.NOTHING
    return if (hidden) words.text(R.string.incoming_call_somebody) else store.read { nameOf(call.partner, words) }
}

/** Every second while [counting]. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun seconds(counting: Flow<Boolean>): Flow<Unit> = counting.distinctUntilChangedBy { it }.flatMapLatest { on ->
    flow {
        do {
            emit(Unit)
            delay(1_000)
        } while (on)
    }
}
