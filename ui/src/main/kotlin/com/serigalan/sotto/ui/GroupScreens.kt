// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.rememberPagedState

/** What holds for a group, and what of it can be changed here. */
@Immutable
data class GroupSettingsUi(
    val name: String,
    val about: String,
    val canEdit: Boolean,
    val admin: Boolean,
    val onlyAdmins: Boolean,
    val link: Boolean,
    /** How many ask to join, and how many were asked to. */
    val requests: Int = 0,
    val invites: Int = 0,
)

open class GroupSettingsActions {
    open fun back() = Unit
    open fun name() = Unit
    open fun about() = Unit
    open fun onlyAdmins(on: Boolean) = Unit
    open fun link() = Unit
    open fun requests() = Unit
    open fun invites() = Unit
}

@Composable
fun GroupSettingsScreen(ui: GroupSettingsUi, on: GroupSettingsActions) {
    Screen(stringResource(R.string.group_settings), on::back) {
        val yes = stringResource(R.string.on)
        val no = stringResource(R.string.off)
        Menu {
            if (ui.canEdit) page(R.string.group_name, ui.name, on::name) else fact(R.string.group_name, ui.name)
            if (ui.canEdit || ui.about.isNotEmpty()) page(R.string.group_description, ui.about.ifEmpty { null }, on::about)
            if (ui.admin) switch(R.string.group_only_admins, ui.onlyAdmins, onChange = on::onlyAdmins) else if (ui.onlyAdmins) fact(R.string.group_only_admins, yes)
            if (ui.admin) page(R.string.group_link, if (ui.link) yes else no, on::link)
            if (ui.admin && ui.requests > 0) page(R.string.group_requests, "${ui.requests}", on::requests)
            if (ui.invites > 0) page(R.string.group_invites, "${ui.invites}", on::invites)
        }
    }
}

/** What there is to do with the link stands here only while there is one. */
@Immutable
data class GroupLinkUi(val on: Boolean, val asks: Boolean)

open class GroupLinkActions {
    open fun back() = Unit
    open fun on(on: Boolean) = Unit
    open fun asks(on: Boolean) = Unit
    open fun share() = Unit
    open fun copy() = Unit
    open fun code() = Unit
    open fun reset() = Unit
}

@Composable
fun GroupLinkScreen(group: String, ui: GroupLinkUi, on: GroupLinkActions) {
    Screen(stringResource(R.string.group_link), on::back, group) {
        Menu {
            switch(R.string.group_link, ui.on, onChange = on::on)
            if (ui.on) {
                page(R.string.share_link, onClick = on::share)
                action(R.string.copy, onClick = on::copy)
                page(R.string.link_code, onClick = on::code)
                switch(R.string.group_link_asks, ui.asks, onChange = on::asks)
                action(R.string.group_link_reset, onClick = on::reset)
            }
        }
    }
}

/** Everyone who asks to join a group. */
@Composable
fun RequestsScreen(group: String, people: List<ContactUi>, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    Screen(stringResource(R.string.group_requests), onBack, group) {
        Rows(people.size, { people[it].id }) { i -> MenuRow(people[i].name, { onOpen(people[i].id) }, people[i].detail) }
    }
}

/** Whether someone may join; the page is the question, so nothing asks again. */
@Composable
fun RequestScreen(name: String, group: String, onBack: () -> Unit, onApprove: () -> Unit, onDecline: () -> Unit) {
    Screen(name, onBack, group) {
        Menu {
            action(R.string.group_approve, onClick = onApprove)
            action(R.string.group_decline, onClick = onDecline)
        }
    }
}

/** Everyone who was invited and has not answered yet. */
@Composable
fun InvitesScreen(group: String, people: List<ContactUi>, onBack: () -> Unit, onOpen: ((Long) -> Unit)?) {
    Screen(stringResource(R.string.group_invites), onBack, group) {
        Rows(people.size, { people[it].id }) { i -> people[i].let { EntryRow(it.name, it.detail, onClick = onOpen?.let { open -> { open(people[i].id) } }) } }
    }
}

/** Who is to be admin once the only one there is has left. */
@Composable
fun HeirScreen(group: String, people: List<ContactUi>, onBack: () -> Unit, onChoose: (ContactUi) -> Unit) {
    Screen(stringResource(R.string.choose_admin), onBack, group) {
        Rows(people.size, { people[it].id }) { i -> EntryRow(people[i].name) { onChoose(people[i]) } }
    }
}

/** What a group link leads to. */
sealed interface JoinUi {
    data object Looking : JoinUi
    data class Not(val why: String) : JoinUi

    @Immutable
    data class Group(val name: String, val members: Int, val about: String, val asks: Boolean, val waiting: Boolean, val save: SaveUi = SaveUi()) : JoinUi
}

@Composable
fun JoinScreen(ui: JoinUi, onBack: () -> Unit, onJoin: () -> Unit) {
    val group = ui as? JoinUi.Group
    Screen(stringResource(R.string.join_group), onBack, foot = if (group == null || group.waiting) null else ({
        val label = stringResource(if (group.asks) R.string.join_ask else R.string.join)
        PrimaryButton(if (group.save.busy) stringResource(R.string.loading) else label, onJoin, Modifier.fillMaxWidth().padding(16.dp), enabled = !group.save.busy)
    })) {
        when (ui) {
            JoinUi.Looking -> EmptyState(stringResource(R.string.loading))
            is JoinUi.Not -> EmptyState(ui.why)
            is JoinUi.Group -> PagedList(rememberPagedState(), inset = false) {
                EntryRow(ui.name, pluralStringResource(R.plurals.people_count, ui.members, ui.members))
                if (ui.about.isNotEmpty()) FormText(ui.about)
                FormText(stringResource(if (ui.waiting) R.string.join_waiting else if (ui.asks) R.string.join_asks else R.string.join_shows))
                ui.save.trouble?.let { FormText(it, strong = true) }
            }
        }
    }
}
