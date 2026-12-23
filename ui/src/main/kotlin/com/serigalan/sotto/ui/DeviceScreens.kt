// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.rememberPagedState

/** What it means to be the main device, and the button for it. Some accounts want a code from an app that makes such codes. */
@Composable
fun BecomeMainScreen(save: SaveUi, needsCode: Boolean, onBack: () -> Unit, onBecome: (String) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    Screen(stringResource(R.string.become_main), onBack.takeIf { !save.busy }) {
        PagedList(rememberPagedState(), inset = false) {
            TextMMD(stringResource(R.string.become_main_text), Modifier.padding(16.dp), style = KitType.Body)
            if (needsCode) InputField(
                stringResource(R.string.one_time_code), code, { code = it.filter(Char::isDigit).take(6) }, keyboardType = KeyboardType.Number, imeAction = ImeAction.Done, enabled = !save.busy,
            )
            SaveButton(save, !needsCode || code.length == 6, stringResource(R.string.set_as_main), stringResource(R.string.working)) { onBecome(code) }
        }
    }
}

/** The other devices of the account, each with when it was last seen; before them the way to one more. Null until they are known. */
@Composable
fun DevicesScreen(devices: List<FactUi>?, trouble: String?, onBack: () -> Unit, onAdd: () -> Unit, onOpen: (Int) -> Unit) {
    Screen(stringResource(R.string.linked_devices), onBack) {
        if (devices == null) EmptyState(trouble ?: stringResource(R.string.connecting))
        else Rows(devices.size + 1) { i ->
            if (i == 0) ActionRow(stringResource(R.string.link_device), onAdd, Glyphs.Add)
            else devices[i - 1].let { EntryRow(it.label, it.value) { onOpen(i - 1) } }
        }
    }
}

/** A device was found that wants to be let in. */
@Composable
fun LinkDeviceScreen(trouble: String?, onBack: () -> Unit, onLink: (history: Boolean) -> Unit) {
    var history by rememberSaveable { mutableStateOf(true) }
    Screen(stringResource(R.string.link_device), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            TextMMD(stringResource(R.string.link_device_text), Modifier.padding(16.dp), style = KitType.Body)
            SwitchRow(stringResource(R.string.hand_over_history), history, { history = it })
            SaveButton(SaveUi(trouble = trouble), true, stringResource(R.string.link)) { onLink(history) }
        }
    }
}

/** The device is being let in. How far that is says [step], and what more there is to it, [detail]; handing over the history can be called off. */
@Composable
fun LinkingDeviceScreen(step: String, detail: String?, onCancel: (() -> Unit)?) {
    Screen(stringResource(R.string.link_device), foot = {
        if (onCancel != null) SecondaryButton(stringResource(R.string.cancel), onCancel, Modifier.fillMaxWidth().padding(16.dp))
    }) {
        Middle(listOfNotNull(step, detail).joinToString("\n"))
    }
}

/**
 * What the camera sees, while it is looked through for a code. The picture is renewed seldom, as E Ink could not follow
 * any faster. Where there is none, [notice] says why.
 */
@Composable
fun ScanScreen(title: String, picture: ImageBitmap?, notice: String?, onBack: () -> Unit, onPicture: () -> Unit, onPaste: (() -> Unit)? = null) {
    Screen(title, onBack, foot = {
        Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            SecondaryButton(stringResource(R.string.choose_picture), onPicture, Modifier.weight(1f), ButtonSize.MEDIUM)
            if (onPaste != null) SecondaryButton(stringResource(R.string.paste), onPaste, Modifier.weight(1f), ButtonSize.MEDIUM)
        }
    }) {
        Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f, fill = false).aspectRatio(1f).border(2.dp, Ink), Alignment.Center) {
                if (picture != null) Image(picture, null, Modifier.fillMaxSize().padding(2.dp), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
                else if (notice != null) TextMMD(notice, Modifier.padding(16.dp), style = KitType.Body, textAlign = TextAlign.Center)
            }
            if (notice == null) TextMMD(stringResource(R.string.point_at_code), Modifier.padding(top = 12.dp), style = KitType.BodySmall, textAlign = TextAlign.Center)
        }
    }
}
