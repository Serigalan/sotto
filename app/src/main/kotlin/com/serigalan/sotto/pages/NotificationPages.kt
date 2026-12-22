// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.AlertKeys
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.device.Alerts
import com.serigalan.sotto.ui.NotificationsScreen
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.NotifyScreen
import com.serigalan.sotto.ui.NotifyUi
import com.serigalan.sotto.ui.PatternScreen
import com.serigalan.sotto.ui.ShownScreen
import com.serigalan.sotto.ui.SoundScreen
import com.serigalan.sotto.ui.SoundUi
import com.serigalan.sotto.ui.StrengthScreen
import com.serigalan.sotto.ui.VibrationScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The kinds of notifications there are. */
class NotificationsPage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() {
        val now by parts.choices.collectAsStateWithLifecycle()
        NotificationsScreen(now.alerts.filterKeys { !it.call }, { nav.back() }) { nav.open(NotifyPage(parts, it)) }
    }
}

/** A page about one kind of notifications. */
abstract class AlertPage(parts: Parts, protected val kind: NotifyKind) : Page(parts) {
    private var playing: Alerts.Playing? = null

    protected fun change(new: NotifyUi) {
        parts.app.scope.launch { parts.store.write { AlertKeys(kind).write(this, new) } }
    }

    /** Lets what was just chosen be heard or felt, in place of what was tried before. */
    protected fun sample(play: Alerts.() -> Alerts.Playing) {
        playing?.stop()
        playing = parts.notifier.alerts.play()
    }

    override fun close() {
        playing?.stop()
        super.close()
    }

    @Composable
    override fun Show() {
        val now by parts.choices.collectAsStateWithLifecycle()
        Show(now.alert(kind))
    }

    @Composable protected abstract fun Show(its: NotifyUi)
}

class NotifyPage(parts: Parts, kind: NotifyKind) : AlertPage(parts, kind) {
    @Composable
    override fun Show(its: NotifyUi) = NotifyScreen(
        kind, its, { nav.back() }, onTurn = { change(its.copy(on = it)) }, onSound = { nav.open(SoundPage(parts, kind)) },
        onVibration = { nav.open(VibrationPage(parts, kind)) }, onShown = { nav.open(ShownPage(parts, kind)) },
    )
}

class SoundPage(parts: Parts, kind: NotifyKind) : AlertPage(parts, kind) {
    private var sounds = emptyList<SoundUi>()

    override suspend fun ready() {
        sounds = withContext(Dispatchers.IO) { parts.notifier.alerts.builtIn(kind) }
    }

    @Composable
    override fun Show(its: NotifyUi) = SoundScreen(kind, its.sound, sounds, { nav.back() }) {
        change(its.copy(sound = it))
        sample { trySound(kind, it) }
    }
}

class VibrationPage(parts: Parts, kind: NotifyKind) : AlertPage(parts, kind) {
    @Composable
    override fun Show(its: NotifyUi) = VibrationScreen(kind, its, { nav.back() }, { nav.open(StrengthPage(parts, kind)) }) { nav.open(PatternPage(parts, kind)) }
}

class StrengthPage(parts: Parts, kind: NotifyKind) : AlertPage(parts, kind) {
    @Composable
    override fun Show(its: NotifyUi) = StrengthScreen(its.strength, { nav.back() }) { strength ->
        its.copy(strength = strength).let { new ->
            change(new)
            sample { tryVibration(kind, new) }
        }
    }
}

class PatternPage(parts: Parts, kind: NotifyKind) : AlertPage(parts, kind) {
    @Composable
    override fun Show(its: NotifyUi) = PatternScreen(its.pattern, { nav.back() }) { pattern ->
        its.copy(pattern = pattern).let { new ->
            change(new)
            sample { tryVibration(kind, new) }
        }
    }
}

class ShownPage(parts: Parts, kind: NotifyKind) : AlertPage(parts, kind) {
    @Composable
    override fun Show(its: NotifyUi) = ShownScreen(kind, its.shown, { nav.back() }) { change(its.copy(shown = it)) }
}
