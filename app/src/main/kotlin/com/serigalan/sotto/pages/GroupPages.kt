// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.PersistableBundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.GroupLinkResult
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Grp
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.ChoosePeopleScreen
import com.serigalan.sotto.ui.CodeScreen
import com.serigalan.sotto.ui.ContactUi
import com.serigalan.sotto.ui.EditTextScreen
import com.serigalan.sotto.ui.GroupLinkActions
import com.serigalan.sotto.ui.GroupLinkScreen
import com.serigalan.sotto.ui.GroupLinkUi
import com.serigalan.sotto.ui.GroupSettingsActions
import com.serigalan.sotto.ui.GroupSettingsScreen
import com.serigalan.sotto.ui.GroupSettingsUi
import com.serigalan.sotto.ui.HeirScreen
import com.serigalan.sotto.ui.InvitesScreen
import com.serigalan.sotto.ui.JoinScreen
import com.serigalan.sotto.ui.JoinUi
import com.serigalan.sotto.ui.LONGEST_DESCRIPTION
import com.serigalan.sotto.ui.LONGEST_GROUP_NAME
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.RequestScreen
import com.serigalan.sotto.ui.RequestsScreen
import com.serigalan.sotto.ui.SaveUi
import com.serigalan.sotto.ui.TextScreen
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Whether we may change the name and the like, and whether we may add people. */
internal val Grp.canEdit get() = standing == Standing.ADMIN || (standing == Standing.MEMBER && !admins_edit)
internal val Grp.canAdd get() = standing == Standing.ADMIN || (standing == Standing.MEMBER && !admins_add)

/** The contacts that match a search, but for those in [without]. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun people(parts: Parts, search: Flow<String>, without: SottoDb.() -> Set<Long> = { emptySet() }): Flow<List<ContactUi>> = search.flatMapLatest { text ->
    parts.live(Table.PERSON, Table.MEMBER) { words ->
        val self = Names(this, words).self
        val out = without()
        (if (text.isBlank()) personQueries.contacts(self).executeAsList().map { ContactUi(it.id, it.name, null) }
        else personQueries.named(self, text.trim().plain(), text.digits()).executeAsList().filter { it.known }.map { ContactUi(it.id, it.name, null) }).filter { it.id !in out }
    }
}

/** A new group begins with who is in it, and then gets its name. */
class NewGroupPage(parts: Parts) : Page(parts) {
    private val search = MutableStateFlow("")
    private val chosen = MutableStateFlow(emptySet<Long>())
    private val people = people(parts, search).held()

    override suspend fun ready() {
        people.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val all by people.collectAsStateWithLifecycle()
        val text by search.collectAsStateWithLifecycle()
        val picked by chosen.collectAsStateWithLifecycle()
        ChoosePeopleScreen(
            parts.words.text(R.string.new_group), parts.words.text(R.string.next), all ?: return, picked, needed = false, busy = false, text, { search.value = it },
            { nav.back() }, { person, on -> chosen.update { if (on) it + person else it - person } }, { nav.open(NewGroupNamePage(parts, picked.toList())) },
        )
    }
}

class NewGroupNamePage(parts: Parts, private val people: List<Long>) : Page(parts) {
    private val saving = Saving(parts, scope)

    @Composable
    override fun Show() {
        val state by saving.ui.collectAsStateWithLifecycle()
        val words = parts.words
        EditTextScreen(
            words.text(R.string.group_name), null, "", LONGEST_GROUP_NAME, state, { nav.back() }, { title ->
                var chat: Long? = null
                saving.start({
                    chat = parts.groups.create(title, people)
                    if (chat == null) words.text(R.string.offline) else null
                }) { chat?.let(nav::openChat) }
            }, needed = true, label = words.text(R.string.create),
        )
    }
}

class AddMembersPage(parts: Parts, private val group: String) : Page(parts) {
    private val search = MutableStateFlow("")
    private val chosen = MutableStateFlow(emptySet<Long>())
    private val changes = GroupChanges(parts, scope, group)
    private val people = people(parts, search) { grpQueries.members(group).executeAsList().filter { it.role != Role.BANNED }.mapTo(HashSet()) { it.person } }.held()

    override suspend fun ready() {
        people.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val all by people.collectAsStateWithLifecycle()
        val text by search.collectAsStateWithLifecycle()
        val picked by chosen.collectAsStateWithLifecycle()
        val pending by changes.pending.collectAsStateWithLifecycle()
        ChoosePeopleScreen(
            parts.words.text(R.string.add_member), parts.words.text(R.string.add), all ?: return, picked, needed = true, busy = pending.isNotEmpty(), text, { search.value = it },
            { nav.back() }, { person, on -> chosen.update { if (on) it + person else it - person } }, { changes.start(GroupEdit.Add(picked.toList())) { nav.back() } },
        )
    }
}

/** What holds for a group and can be changed by whoever may. */
class GroupSettingsPage(parts: Parts, private val group: String) : Page(parts) {
    private val changes = GroupChanges(parts, scope, group)
    private val ui = combine(
        parts.live(Table.GRP, Table.MEMBER) { words ->
            val row = grpQueries.byId(group).executeAsOneOrNull() ?: return@live null
            val roles = grpQueries.members(group).executeAsList().groupingBy { it.role }.eachCount()
            GroupSettingsUi(
                row.title.ifEmpty { words.text(R.string.group) }, row.about, row.canEdit, row.standing == Standing.ADMIN, row.only_admins_write, row.link_open,
                roles[Role.ASKING] ?: 0, roles[Role.INVITED] ?: 0,
            )
        },
        changes.pending,
    ) { ui, pending -> pending.last<GroupEdit.OnlyAdminsWrite>()?.let { ui?.copy(onlyAdmins = it.on) } ?: ui }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val shown = now ?: return
        GroupSettingsScreen(shown, object : GroupSettingsActions() {
            override fun back() {
                nav.back()
            }

            override fun name() = nav.open(GroupTextPage(parts, group, GroupTextPage.What.NAME))
            override fun about() = nav.open(GroupTextPage(parts, group, GroupTextPage.What.ABOUT))
            override fun onlyAdmins(on: Boolean) = changes.start(GroupEdit.OnlyAdminsWrite(on))
            override fun link() = nav.open(GroupLinkPage(parts, group))
            override fun requests() = nav.open(RequestsPage(parts, group))
            override fun invites() = nav.open(InvitesPage(parts, group))
        })
    }
}

/** The name of a group or what is said about it: to be changed, or only to be read. */
class GroupTextPage(parts: Parts, private val group: String, private val what: What) : Page(parts) {
    enum class What { NAME, ABOUT }

    private val row = parts.live(Table.GRP) { grpQueries.byId(group).executeAsOneOrNull() }.held()
    private val saving = Saving(parts, scope)

    override suspend fun ready() {
        row.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by row.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        val words = parts.words
        val it = now ?: return
        val name = what == What.NAME
        val title = words.text(if (name) R.string.group_name else R.string.group_description)
        if (!it.canEdit) return TextScreen(title, it.about.lines(), { nav.back() }, it.title)
        EditTextScreen(
            title, if (name) null else it.title, if (name) it.title else it.about, if (name) LONGEST_GROUP_NAME else LONGEST_DESCRIPTION, state, { nav.back() },
            { text -> saving.start({ parts.groups.edit(group, if (name) GroupEdit.Rename(text) else GroupEdit.Describe(text)).trouble(words) }) { nav.back() } },
            hint = if (name) null else words.text(R.string.group_description_hint), long = !name, needed = name,
        )
    }
}

class GroupLinkPage(parts: Parts, private val group: String) : Page(parts) {
    private class Now(val title: String, val ui: GroupLinkUi)

    private val changes = GroupChanges(parts, scope, group)
    private val now = combine(parts.live(Table.GRP) { grpQueries.byId(group).executeAsOneOrNull() }, changes.pending) { row, pending ->
        row?.let { Now(it.title, pending.last<GroupEdit.Link>()?.run { GroupLinkUi(open, asks) } ?: GroupLinkUi(it.link_open, it.link_asks)) }
    }.held()

    override suspend fun ready() {
        now.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val shown by now.collectAsStateWithLifecycle()
        val (title, ui) = shown?.run { title to ui } ?: return
        val activity = LocalContext.current as Activity
        val ask = rememberAsk()
        val words = parts.words
        GroupLinkScreen(title, ui, object : GroupLinkActions() {
            private fun with(use: (String) -> Unit) {
                scope.launch { parts.groups.link(group)?.let(use) }
            }

            override fun back() {
                nav.back()
            }

            override fun on(on: Boolean) = changes.start(GroupEdit.Link(on, ui.asks))
            override fun asks(on: Boolean) = changes.start(GroupEdit.Link(true, on))
            override fun share() = with { activity.shareText(it) }
            override fun copy() = with { parts.copy(it) }
            override fun code() = with { nav.open(CodePage(parts, words.text(R.string.group_link), title, it)) }
            override fun reset() = ask(words.text(R.string.ask_reset_link), words.text(R.string.reset), words.text(R.string.ask_reset_link_text)) { changes.start(GroupEdit.NewLink) }
        })
    }
}

/** Something for another phone to scan. */
class CodePage(
    parts: Parts, private val title: String, private val subtitle: String?, private val content: String, private val bytes: Boolean = false,
    private val button: String? = null, private val onButton: () -> Unit = {},
) : Page(parts) {
    @Composable
    override fun Show() = CodeScreen(title, subtitle, content, { nav.back() }, bytes, button, onButton)
}

internal fun Activity.shareText(text: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

/** Copies something that is nobody else's business: Android does not show it then. */
internal fun Parts.copy(text: String) {
    val clip = ClipData.newPlainText(null, text)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    app.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    nav.say(words.text(R.string.copied))
}

/** Those of a group with a certain role, such as everyone who asks to join. */
private fun Parts.peopleAs(role: Role, group: String, detail: SottoDb.(Names, Words, Long?) -> String? = { _, _, _ -> null }) = live(Table.GRP, Table.MEMBER, Table.PERSON) { words ->
    val names = Names(this, words)
    val title = grpQueries.byId(group).executeAsOneOrNull()?.title.orEmpty()
    title to grpQueries.members(group).executeAsList().filter { it.role == role }.map { ContactUi(it.person, names.of(it.person), detail(names, words, it.added_by)) }
}

class RequestsPage(parts: Parts, private val group: String) : Page(parts) {
    private val asking = parts.peopleAs(Role.ASKING, group).held()

    override suspend fun ready() {
        asking.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by asking.collectAsStateWithLifecycle()
        val (title, people) = now ?: return
        RequestsScreen(title, people, { nav.back() }) { person -> nav.open(RequestPage(parts, group, title, person, people.first { it.id == person }.name)) }
    }
}

class RequestPage(parts: Parts, group: String, private val title: String, private val person: Long, private val name: String) : Page(parts) {
    private val changes = GroupChanges(parts, scope, group)

    @Composable
    override fun Show() = RequestScreen(name, title, { nav.back() }, { changes.start(GroupEdit.Approve(person)) { nav.back() } }) { changes.start(GroupEdit.Remove(person)) { nav.back() } }
}

class InvitesPage(parts: Parts, private val group: String) : Page(parts) {
    private val changes = GroupChanges(parts, scope, group)
    private val invited = parts.peopleAs(Role.INVITED, group) { names, words, by -> by?.let { words.text(R.string.invited_by, names.of(it)) } }.held()
    private val admin = parts.live(Table.GRP) { grpQueries.byId(group).executeAsOneOrNull()?.standing == Standing.ADMIN }.held()

    override suspend fun ready() {
        invited.filterNotNull().first()
        admin.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by invited.collectAsStateWithLifecycle()
        val may by admin.collectAsStateWithLifecycle()
        val (title, people) = now ?: return
        val ask = rememberAsk()
        val revoke = { person: Long -> ask(parts.words.text(R.string.ask_revoke_invite), parts.words.text(R.string.revoke), people.first { it.id == person }.name) { changes.start(GroupEdit.Remove(person)) } }
        InvitesScreen(title, people, { nav.back() }, revoke.takeIf { may == true })
    }
}

/** The only admin names another one before leaving. */
class HeirPage(parts: Parts, private val group: String) : Page(parts) {
    private val changes = GroupChanges(parts, scope, group)
    private val members = parts.peopleAs(Role.MEMBER, group).held()

    override suspend fun ready() {
        members.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by members.collectAsStateWithLifecycle()
        val (title, people) = now ?: return
        val ask = rememberAsk()
        HeirScreen(title, people, { nav.back() }) { heir ->
            ask(parts.words.text(R.string.ask_leave_group), parts.words.text(R.string.leave), parts.words.text(R.string.ask_leave_heir, heir.name)) { changes.start(GroupEdit.Leave(heir.id)) { nav.toFirst() } }
        }
    }
}

/** What a group link leads to, and joining it. */
class JoinPage(parts: Parts, private val link: String) : Page(parts) {
    private val ui = MutableStateFlow<JoinUi>(JoinUi.Looking)

    init {
        scope.launch {
            when (val found = parts.through { parts.groups.look(link) }) {
                is GroupLinkResult.Joined -> open(found.chat)
                is GroupLinkResult.Not -> ui.value = JoinUi.Not(found.trouble(parts.words))
                is GroupLinkResult.Found -> found.preview.run {
                    val chat = chat
                    if (chat != null) open(chat) else ui.value = JoinUi.Group(title.ifEmpty { parts.words.text(R.string.group) }, members, about, asks, waiting)
                }
            }
        }
    }

    private fun open(chat: Long) = nav.open(ChatPage(parts, chat), replace = true)

    private fun join() {
        val group = ui.value as? JoinUi.Group ?: return
        if (group.save.busy) return
        ui.value = group.copy(save = SaveUi(busy = true))
        scope.launch {
            when (val result = parts.through { parts.groups.join(link) }) {
                is GroupLinkResult.Joined -> open(result.chat)
                is GroupLinkResult.Not -> ui.value = group.copy(save = SaveUi(trouble = result.trouble(parts.words)))
                is GroupLinkResult.Found -> ui.value = group
            }
        }
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        JoinScreen(now, { nav.back() }, ::join)
    }
}
