// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SecondaryButton

/** The first page while the phone is not linked. */
@Composable
fun WelcomeScreen(onLink: () -> Unit, onRestore: () -> Unit) {
    Screen(stringResource(R.string.sotto), foot = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(stringResource(R.string.link_with_signal), onLink, Modifier.fillMaxWidth(), ButtonSize.MEDIUM)
            SecondaryButton(stringResource(R.string.restore_backup), onRestore, Modifier.fillMaxWidth(), ButtonSize.MEDIUM)
        }
    }) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextMMD(stringResource(R.string.signal_on_kompakt), style = KitType.Name)
            TextMMD(stringResource(R.string.joins_as_device), style = KitType.Body)
            TextMMD(stringResource(R.string.no_account_yet), style = KitType.BodySmall)
            TextMMD(stringResource(R.string.not_by_signal), style = KitType.BodySmall)
        }
    }
}

/** How far linking is. */
sealed interface LinkUi {
    data object Connecting : LinkUi

    /** To be scanned with the main device. */
    @Immutable
    data class Code(val url: String) : LinkUi

    data object Adding : LinkUi

    @Immutable
    data class Failed(val why: String) : LinkUi
}

/** Links the phone; or once [linked], links it anew so that the main device can hand over its history. */
@Composable
fun LinkScreen(ui: LinkUi, linked: Boolean, onBack: () -> Unit, onAgain: () -> Unit) {
    Screen(stringResource(if (linked) R.string.transfer_history else R.string.link_with_signal), onBack.takeIf { ui != LinkUi.Adding }, foot = {
        if (ui is LinkUi.Failed) PrimaryButton(stringResource(R.string.try_again), onAgain, Modifier.fillMaxWidth().padding(16.dp))
    }) {
        when (ui) {
            is LinkUi.Code -> Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                QrCode(ui.url, stringResource(R.string.code_to_scan), Modifier.fillMaxWidth().widthIn(max = 280.dp))
                TextMMD(stringResource(R.string.where_to_scan), Modifier.padding(top = 16.dp), style = KitType.BodySmall)
            }
            LinkUi.Connecting -> Middle(stringResource(R.string.connecting))
            LinkUi.Adding -> Middle(stringResource(R.string.adding_device))
            is LinkUi.Failed -> Middle(ui.why)
        }
    }
}

/** Asked once after linking: whether Sotto may work while the phone sleeps. */
@Composable
fun StayConnectedScreen(onLater: () -> Unit, onAllow: () -> Unit) {
    Screen(stringResource(R.string.stay_connected), foot = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(stringResource(R.string.allow), onAllow, Modifier.fillMaxWidth())
            SecondaryButton(stringResource(R.string.later), onLater, Modifier.fillMaxWidth())
        }
    }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextMMD(stringResource(R.string.stay_connected_title), style = KitType.Name)
            TextMMD(stringResource(R.string.stay_connected_text), style = KitType.Body)
        }
    }
}

/** The database cannot be opened any more, because the phone lost its key. */
@Composable
fun LostScreen(onStartOver: () -> Unit) {
    Screen(stringResource(R.string.sotto), foot = {
        PrimaryButton(stringResource(R.string.start_over), onStartOver, Modifier.fillMaxWidth().padding(16.dp))
    }) {
        TextMMD(stringResource(R.string.data_lost), Modifier.padding(16.dp), style = KitType.Body)
    }
}

/** One plain line in the middle of the page, about what goes on. */
@Composable
internal fun Middle(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        TextMMD(text, style = KitType.Body, textAlign = TextAlign.Center)
    }
}
