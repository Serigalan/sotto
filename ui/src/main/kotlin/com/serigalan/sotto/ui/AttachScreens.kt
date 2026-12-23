// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.CheckRow
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SearchPill
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.rememberRowPagerState
import java.util.Locale

/** What the plus beside the line to write in offers. */
@Composable
fun AttachScreen(poll: Boolean, onBack: () -> Unit, onPhoto: () -> Unit, onFile: () -> Unit, onPoll: () -> Unit, onPlace: () -> Unit) {
    Screen(stringResource(R.string.attach), onBack) {
        Menu {
            page(R.string.choose_photo, onClick = onPhoto)
            page(R.string.choose_file, onClick = onFile)
            if (poll) page(R.string.poll_new, onClick = onPoll)
            page(R.string.send_place, onClick = onPlace)
        }
    }
}

/**
 * The photos about to be sent, of which one is [shown], with a line to write below them. The plus leads to more, as long as
 * there may be any. One alone can be sent for a single look.
 */
@Composable
fun SendPhotosScreen(shown: ImageBitmap?, count: Int, onBack: () -> Unit, onMore: (() -> Unit)?, onSend: (text: String, once: Boolean) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(false) }
    val once = chosen && count == 1
    val more = if (onMore == null || once) emptyList() else listOf(HeaderAction(Glyphs.Add, stringResource(R.string.add_photo), onClick = onMore))
    Screen(stringResource(R.string.send_photo), onBack, if (count > 1) pluralStringResource(R.plurals.photo_count, count, count) else null, more, foot = {
        Column {
            if (!once) InputField(null, text, { text = it }, hint = stringResource(R.string.write_here), capitalization = KeyboardCapitalization.Sentences, wrap = true)
            if (count == 1) SwitchRow(stringResource(R.string.send_once), once, { chosen = it })
            PrimaryButton(stringResource(R.string.send), { onSend(if (once) "" else text.trim(), once) }, Modifier.fillMaxWidth().padding(16.dp), enabled = shown != null)
        }
    }) {
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            if (shown == null) TextMMD(stringResource(R.string.loading), style = KitType.Body)
            else Image(shown, stringResource(R.string.photo), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

/** Something that can be ticked: a message to forward, or a chat to forward to. */
@Immutable
data class PickUi(val id: Long, val title: String, val detail: String?)

/** Which messages to forward; begins at the one it was chosen on. */
@Composable
fun ForwardScreen(messages: List<PickUi>, picked: Set<Long>, start: Int, onBack: () -> Unit, onPick: (Long, Boolean) -> Unit, onNext: () -> Unit) {
    Screen(stringResource(R.string.forward), onBack, pluralStringResource(R.plurals.forward_picked, picked.size, picked.size), foot = {
        PrimaryButton(stringResource(R.string.next), onNext, Modifier.fillMaxWidth().padding(16.dp), enabled = picked.isNotEmpty())
    }) {
        Rows(messages.size, { messages[it].id }, rememberRowPagerState(start)) { i ->
            messages[i].let { CheckRow(it.title, it.id in picked, { on -> onPick(it.id, on) }, it.detail) }
        }
    }
}

/** The chats something is to be sent to, such as messages from another chat. */
@Composable
fun SendToScreen(
    title: String, subtitle: String?, chats: List<PickUi>, picked: Set<Long>, search: String, onSearch: (String) -> Unit,
    onBack: () -> Unit, onPick: (Long, Boolean) -> Unit, onSend: () -> Unit,
) {
    Screen(title, onBack, subtitle, foot = {
        PrimaryButton(stringResource(R.string.send), onSend, Modifier.fillMaxWidth().padding(16.dp), enabled = picked.isNotEmpty())
    }) {
        Column {
            SearchPill(search, onSearch, stringResource(R.string.search), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
            Box(Modifier.weight(1f)) {
                key(search) {
                    if (chats.isEmpty()) EmptyState(stringResource(R.string.nothing_found))
                    else Rows(chats.size, { chats[it].id }, oneLine = true) { i -> chats[i].let { CheckRow(it.title, it.id in picked, { on -> onPick(it.id, on) }) } }
                }
            }
        }
    }
}

/** How far finding the phone's own place is. */
sealed interface PlaceUi {
    /** [seconds] since the search began. */
    data class Searching(val seconds: Int) : PlaceUi

    /** Found, within [accuracy] metres; [refining] while something better may still come. */
    data class Found(val place: Place, val accuracy: Int?, val refining: Boolean = false) : PlaceUi

    /** Turned off on the phone. */
    data object Off : PlaceUi

    /** Sotto may not know it. */
    data object Denied : PlaceUi
    data object NotFound : PlaceUi
}

/** Finds the phone's own place and offers to send it. */
@Composable
fun PlaceScreen(ui: PlaceUi, onBack: () -> Unit, onSend: (Place) -> Unit, onAgain: () -> Unit, onSettings: () -> Unit) {
    Screen(stringResource(R.string.send_place), onBack, foot = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val wide = Modifier.fillMaxWidth()
            when (ui) {
                is PlaceUi.Searching -> Unit
                is PlaceUi.Found -> {
                    SecondaryButton(stringResource(R.string.place_again), onAgain, wide)
                    PrimaryButton(stringResource(R.string.send), { onSend(ui.place) }, wide)
                }
                PlaceUi.Off -> PrimaryButton(stringResource(R.string.place_settings), onSettings, wide)
                PlaceUi.Denied, PlaceUi.NotFound -> PrimaryButton(stringResource(R.string.place_again), onAgain, wide)
            }
        }
    }) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (ui) {
                is PlaceUi.Searching -> {
                    TextMMD(stringResource(R.string.place_searching), style = KitType.Name)
                    TextMMD(stringResource(R.string.place_searching_for, ui.seconds), style = KitType.Body)
                }
                is PlaceUi.Found -> {
                    TextMMD(stringResource(R.string.place_found), style = KitType.Name)
                    TextMMD("%.5f, %.5f".format(Locale.ROOT, ui.place.latitude, ui.place.longitude), style = KitType.Body)
                    if (ui.accuracy != null) TextMMD(stringResource(R.string.place_accuracy, ui.accuracy), style = KitType.Body)
                    if (ui.refining) TextMMD(stringResource(R.string.place_refining), style = KitType.BodySmall)
                    TextMMD(stringResource(R.string.place_what_is_sent), style = KitType.BodySmall)
                }
                PlaceUi.Off -> TextMMD(stringResource(R.string.place_off), style = KitType.Body)
                PlaceUi.Denied -> TextMMD(stringResource(R.string.place_denied), style = KitType.Body)
                PlaceUi.NotFound -> TextMMD(stringResource(R.string.place_not_found), style = KitType.Body)
            }
        }
    }
}
