// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.ListRow

/** The emoji to react with; the same six as in Signal. */
val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

@Immutable
data class MessageMenuUi(
    /** How the message begins. */
    val preview: String,
    /** When it was sent, and how far it got. */
    val subtitle: String,
    /** What we reacted with. */
    val mine: String? = null,
    val canAnswer: Boolean = true,
    val canEdit: Boolean = false,
    val canCopy: Boolean = true,
    val canSendAgain: Boolean = false,
    val canForward: Boolean = false,
    /** A file of the message can be put into "Download" or opened elsewhere. */
    val hasFile: Boolean = false,
    /** Who reacted with what, in short; null if nobody did. */
    val reactions: String? = null,
)

open class MessageMenuActions {
    open fun back() = Unit
    open fun react(emoji: String) = Unit
    open fun answer() = Unit
    open fun edit() = Unit
    open fun copy() = Unit
    open fun sendAgain() = Unit
    open fun forward() = Unit
    open fun file() = Unit
    open fun reactions() = Unit
    open fun info() = Unit
    open fun delete() = Unit
}

/** What can be done with a message. Its beginning is the title, so that all of it fits on one page for most messages. */
@Composable
fun MessageMenuScreen(ui: MessageMenuUi, on: MessageMenuActions) {
    Screen(ui.preview, on::back, ui.subtitle) {
        Menu {
            if (ui.canAnswer) row("react") { ReactRow(ui.mine, on::react) }
            if (ui.canSendAgain) action(R.string.send_again, Glyphs.Send, on::sendAgain)
            if (ui.canAnswer) action(R.string.answer, Glyphs.Reply, on::answer)
            if (ui.canEdit) action(R.string.edit, onClick = on::edit)
            if (ui.canForward) page(R.string.forward, onClick = on::forward)
            if (ui.canCopy) action(R.string.copy, onClick = on::copy)
            if (ui.hasFile) page(R.string.file, onClick = on::file)
            page(R.string.delete, onClick = on::delete)
            page(R.string.info, onClick = on::info)
            if (ui.reactions != null) page(R.string.reactions, ui.reactions, on::reactions)
        }
    }
}

@Composable
private fun ReactRow(mine: String?, onReact: (String) -> Unit) {
    ListRow {
        for (emoji in QUICK_REACTIONS) {
            Box(
                Modifier.weight(1f).fillMaxHeight().clickable(interactionSource = null, indication = null, role = Role.Button) { onReact(emoji) }
                    .semantics { contentDescription = emoji },
                contentAlignment = Alignment.Center,
            ) {
                // A frame marks what we reacted with; tapping it again takes it back.
                Box(
                    Modifier.size(44.dp).then(if (emoji == mine) Modifier.border(2.dp, Ink, RoundedCornerShape(10.dp)) else Modifier),
                    contentAlignment = Alignment.Center,
                ) { TextMMD(emoji, style = KitType.Body.copy(fontSize = 28.sp, lineHeight = 34.sp)) }
            }
        }
    }
}

/** What can be done with a file that is not shown here. */
@Composable
fun FileMenuScreen(name: String, detail: String, here: Boolean, onBack: () -> Unit, onSave: () -> Unit, onOpen: () -> Unit) {
    Screen(name, onBack, detail) {
        Menu {
            if (here) {
                action(R.string.save, Glyphs.Download, onSave)
                action(R.string.open_elsewhere, Glyphs.Forward, onOpen)
            }
        }
    }
}

/** Whom a message is deleted for; the page is the question, so nothing asks again. */
@Composable
fun DeleteMessageScreen(everyone: Boolean, onBack: () -> Unit, onForMe: () -> Unit, onForEveryone: () -> Unit) {
    Screen(stringResource(R.string.delete_message), onBack) {
        Menu {
            action(R.string.delete_for_me, onClick = onForMe)
            if (everyone) action(R.string.delete_for_everyone, onClick = onForEveryone)
        }
    }
}

/** Something known about a message, such as when it was sent. */
@Immutable
data class FactUi(val label: String, val value: String)

@Immutable
data class MessageInfoUi(
    val facts: List<FactUi>,
    /** For a message of ours to a group: how many got it, on a page of its own. */
    val recipients: String? = null,
)

@Composable
fun MessageInfoScreen(ui: MessageInfoUi, onBack: () -> Unit, onRecipients: () -> Unit) {
    Screen(stringResource(R.string.info), onBack) {
        Menu {
            for (fact in ui.facts) row(fact.label) { EntryRow(fact.label, fact.value) }
            if (ui.recipients != null) page(R.string.recipients, ui.recipients, onRecipients)
        }
    }
}

/** Who got a message of ours, each with how far it got. */
@Composable
fun RecipientsScreen(people: List<FactUi>, onBack: () -> Unit) {
    Screen(stringResource(R.string.recipients), onBack) {
        Rows(people.size) { i -> EntryRow(people[i].label, people[i].value) }
    }
}

/** Who reacted with what. */
@Composable
fun ReactionsScreen(reactions: List<FactUi>, onBack: () -> Unit) {
    Screen(stringResource(R.string.reactions), onBack) {
        Rows(reactions.size) { i ->
            ListRow {
                TextMMD(reactions[i].label, Modifier.weight(1f), style = KitType.Name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextMMD(reactions[i].value, Modifier.padding(start = 8.dp), style = KitType.BodyLarge)
            }
        }
    }
}
