// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.RowList
import com.serigalan.kompakt.kit.Rule
import com.serigalan.kompakt.kit.SwitchRow

@Immutable
data class ChatDetailsUi(
    val title: String,
    /** The number or the username of a person. */
    val subtitle: String?,
    val muted: Boolean,
    val pinned: Boolean,
    val archived: Boolean,
    /** How long messages stay, and whether that can be changed here. Null while they stay for good. */
    val timer: String?,
    val canSetTimer: Boolean,
    /** Null for the notes to oneself, which nobody else writes. */
    val blocked: Boolean? = null,
    /** Someone whose phone can be compared with this one. */
    val hasSafetyNumber: Boolean = false,
    /** How many are in the group; null for a chat with one person. */
    val members: Int? = null,
    /** Whether we are one of them. */
    val belongs: Boolean = false,
)

open class ChatDetailsActions {
    open fun back() = Unit
    open fun members() = Unit
    open fun group() = Unit
    open fun mute(on: Boolean) = Unit
    open fun pin(on: Boolean) = Unit
    open fun archive(on: Boolean) = Unit
    open fun timer(on: Boolean) = Unit
    open fun duration() = Unit
    open fun block(on: Boolean) = Unit
    open fun safetyNumber() = Unit
    open fun leave() = Unit
    open fun delete() = Unit
}

/** Everything about a chat but what is said in it. */
@Composable
fun ChatDetailsScreen(ui: ChatDetailsUi, on: ChatDetailsActions) {
    Screen(ui.title, on::back, ui.subtitle) {
        val people = ui.members?.let { pluralStringResource(R.plurals.people_count, it, it) }
        Menu {
            if (people != null) page(R.string.members, people, on::members)
            if (ui.belongs) page(R.string.group_settings, onClick = on::group)
            switch(R.string.mute, ui.muted, onChange = on::mute)
            switch(R.string.pin, ui.pinned, onChange = on::pin)
            switch(R.string.archive, ui.archived, onChange = on::archive)
            if (ui.canSetTimer) {
                switch(R.string.disappearing, ui.timer != null, onChange = on::timer)
                if (ui.timer != null) page(R.string.duration, ui.timer, on::duration)
            } else if (ui.timer != null) fact(R.string.messages_stay, ui.timer)
            if (ui.blocked != null) switch(R.string.block, ui.blocked, onChange = on::block)
            if (ui.hasSafetyNumber) page(R.string.safety_number, onClick = on::safetyNumber)
            if (ui.belongs) action(R.string.leave_group, onClick = on::leave)
            action(R.string.delete_chat, onClick = on::delete)
        }
    }
}

/** How long messages stay: seconds and how they are called. */
@Composable
fun DurationScreen(choices: List<Pair<Long, String>>, chosen: Long, onBack: () -> Unit, onChoose: (Long) -> Unit) {
    Screen(stringResource(R.string.duration), onBack, stringResource(R.string.disappearing)) {
        Menu { for ((seconds, label) in choices) choice(label, seconds == chosen) { onChoose(seconds) } }
    }
}

/** Everyone in a group, and first of all, for whoever may do that, the way to more. */
@Composable
fun MembersScreen(people: List<ContactUi>, canAdd: Boolean, onBack: () -> Unit, onAdd: () -> Unit, onOpen: (Long) -> Unit) {
    val before = if (canAdd) 1 else 0
    Screen(stringResource(R.string.members), onBack, pluralStringResource(R.plurals.people_count, people.size, people.size)) {
        Rows(people.size + before, { if (it < before) "add" else people[it - before].id }) { i ->
            if (i < before) ActionRow(stringResource(R.string.add_member), onAdd, Glyphs.Add)
            else people[i - before].let { EntryRow(it.name, it.detail) { onOpen(it.id) } }
        }
    }
}

/** What an admin can do with a member of a group. */
@Composable
fun MemberScreen(name: String, admin: Boolean, onBack: () -> Unit, onMessage: () -> Unit, onAdmin: (Boolean) -> Unit, onRemove: () -> Unit) {
    Screen(name, onBack, if (admin) stringResource(R.string.admin) else null) {
        Menu {
            page(R.string.message_someone, onClick = onMessage)
            action(if (admin) R.string.no_admin else R.string.make_admin) { onAdmin(!admin) }
            action(R.string.remove_member, onClick = onRemove)
        }
    }
}

@Immutable
data class SafetyUi(val name: String, /** 60 digits; null as long as nothing of the other's keys is known. */ val digits: String?, val verified: Boolean)

/** The number that has to be the same on both phones. It takes four rows of the page, and what can be done the other two. */
@Composable
fun SafetyNumberScreen(ui: SafetyUi, onBack: () -> Unit, onCode: () -> Unit, onVerified: (Boolean) -> Unit) {
    Screen(stringResource(R.string.safety_number), onBack, ui.name) {
        if (ui.digits == null) return@Screen EmptyState(stringResource(R.string.safety_none))
        Column(Modifier.fillMaxSize()) {
            // Two rows below, as high as rows are everywhere.
            Column(Modifier.weight((ROWS - 2).toFloat()).fillMaxWidth().padding(16.dp)) {
                for (line in ui.digits.chunked(5).chunked(3)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                        for (part in line) TextMMD(part, style = KitType.BodyLarge.copy(fontFamily = FontFamily.Monospace))
                    }
                }
            }
            Rule()
            Box(Modifier.weight(2f)) {
                RowList(rows = 2) {
                    row("code") { MenuRow(stringResource(R.string.safety_code), onCode) }
                    row("verified") { SwitchRow(stringResource(R.string.safety_verified), ui.verified, onVerified) }
                }
            }
        }
    }
}

/** A code for another phone to scan, as large as the page allows, and below it what else can be done with it. */
@Composable
fun CodeScreen(title: String, subtitle: String?, content: String, onBack: () -> Unit, bytes: Boolean = false, button: String? = null, onButton: () -> Unit = {}) {
    Screen(title, onBack, subtitle, foot = { if (button != null) PrimaryButton(button, onButton, Modifier.fillMaxWidth().padding(16.dp)) }) {
        Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) { QrCode(content, title, Modifier.fillMaxSize(), bytes) }
    }
}
