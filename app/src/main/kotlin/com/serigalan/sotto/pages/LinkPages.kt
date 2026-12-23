// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.activity
import com.serigalan.sotto.core.Line
import com.serigalan.sotto.core.LinkStep
import com.serigalan.sotto.ui.LinkScreen
import com.serigalan.sotto.ui.LinkUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.StayConnectedScreen
import com.serigalan.sotto.ui.WelcomeScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** The first page while the phone is not linked. */
class WelcomePage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() = WelcomeScreen({ nav.open(LinkPage(parts)) }) { nav.open(LinkPage(parts, restore = true)) }
}

/**
 * Links the phone with an account: shows a code that the main device scans. After that a backup can be read, if that was
 * the wish. A phone that is linked already is so anew: only then the main device hands over its history once more.
 */
class LinkPage(parts: Parts, private val restore: Boolean = false) : Page(parts) {
    private val linked = parts.signal.line.value != Line.SIGNED_OUT && nav.isLinked
    private val ui = MutableStateFlow<LinkUi>(LinkUi.Connecting)
    private var linking: Job? = null
    override val holds: Boolean get() = ui.value == LinkUi.Adding

    init {
        begin()
    }

    private fun begin() {
        linking?.cancel()
        linking = scope.launch {
            parts.linking.link(parts.words.text(R.string.device_name)).flowOn(Dispatchers.Default).collect { step ->
                when (step) {
                    LinkStep.Connecting -> ui.value = LinkUi.Connecting
                    is LinkStep.Code -> ui.value = LinkUi.Code(step.url)
                    LinkStep.Registering -> ui.value = LinkUi.Adding
                    is LinkStep.Failed -> ui.value = LinkUi.Failed(parts.words.failed(step.why))
                    LinkStep.Linked -> {
                        ui.value = LinkUi.Connecting
                        parts.startAnew()
                        nav.reset(linked = true, then = if (!parts.app.power.free) StayConnectedPage(parts, restore) else if (restore) RestorePage(parts) else null)
                    }
                }
            }
        }
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        LinkScreen(now, linked, { nav.back() }, ::begin)
    }
}

/** Asks to be let work while the phone sleeps. */
class StayConnectedPage(parts: Parts, private val restore: Boolean = false) : Page(parts) {
    private fun goOn() {
        if (restore) nav.open(RestorePage(parts), replace = true) else nav.back()
    }

    @Composable
    override fun Show() {
        val activity = activity()
        StayConnectedScreen(::goOn) {
            askToStayConnected(activity)
            goOn()
        }
    }
}

/** Has Android ask whether Sotto may go on while the phone sleeps. */
@SuppressLint("BatteryLife")
internal fun askToStayConnected(activity: Activity) {
    val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}"))
    for (way in listOf(ask, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), Intent(Settings.ACTION_SETTINGS))) {
        try {
            return activity.startActivity(way)
        } catch (_: ActivityNotFoundException) {
            // This phone has no such page; the next one is less direct.
        }
    }
}
