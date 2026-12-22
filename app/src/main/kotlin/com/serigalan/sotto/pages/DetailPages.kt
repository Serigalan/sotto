// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.SafetyNumber
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.ChatDetailsActions
import com.serigalan.sotto.ui.ChatDetailsScreen
import com.serigalan.sotto.ui.ChatDetailsUi
import com.serigalan.sotto.ui.ContactUi
import com.serigalan.sotto.ui.DurationScreen
import com.serigalan.sotto.ui.MemberScreen
import com.serigalan.sotto.ui.MembersScreen
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.SafetyNumberScreen
import com.serigalan.sotto.ui.SafetyUi
import com.serigalan.sotto.words.Names
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** How long messages can stay, in seconds; the same choices as in Signal. */
private val DURATIONS = listOf(30L, 300L, 3_600L, 28_800L, 86_400L, 604_800L, 2_419_200L)

/** What messages stay for when the user only turns it on. */
private const val FOUR_WEEKS = 2_419_200L

/** Sets how long messages stay: with one person by a message, for a group on the server. */
private suspend fun Parts.setTimer(chat: Long, seconds: Long): String? {
    val group = store.read { chatQueries.byId(chat).executeAsOne().grp }
    if (group != null) return groups.edit(group, GroupEdit.Timer(seconds)).trouble(words)
    engine.chatting.setTimer(chat, seconds)
    return null
}

/** Everything about a chat but what is said in it. */
class ChatDetailsPage(parts: Parts, private val chat: Long) : Page(parts) {
    /** What is needed besides what is shown: the group, and whether we are its only admin. */
    private class Now(val ui: ChatDetailsUi, val person: Long?, val group: String?, val lastAdmin: Boolean)

    /** What is changed on the server just now, shown as if it were done. */
    private val timer = MutableStateFlow<Long?>(null)
    private val now = combine(parts.live(Table.CHAT, Table.PERSON, Table.GRP, Table.MEMBER) { words ->
        val row = chatQueries.row(chat).executeAsOneOrNull() ?: return@live null
        val names = Names(this, words)
        val person = row.person?.let { personQueries.byId(it).executeAsOne() }
        val group = row.grp?.let { grpQueries.byId(it).executeAsOne() }
        val members = row.grp?.let { id -> grpQueries.members(id).executeAsList().filter { it.role.isIn } }
        val someone = person != null && person.id != names.self
        val ui = ChatDetailsUi(
            title = names.chat(row.person, row.title),
            subtitle = person?.takeIf { someone }?.let { detail(it.number, it.username, words) },
            muted = row.muted_until > parts.app.clock.now(), pinned = row.pinned != null, archived = row.archived,
            timer = row.timer.takeIf { it > 0 }?.let(words.times::span), canSetTimer = group == null || group.canEdit,
            blocked = if (person != null) person.blocked.takeIf { someone } else group?.blocked,
            hasSafetyNumber = someone && person?.aci != null, members = members?.size, belongs = group?.standing?.isIn == true,
        )
        Now(ui, row.person, row.grp, group?.standing == Standing.ADMIN && members!!.size > 1 && members.count { it.role == Role.ADMIN } == 1)
    }, timer) { now, timer ->
        if (now == null || timer == null) now else Now(now.ui.copy(timer = timer.takeIf { it > 0 }?.let(parts.words.times::span)), now.person, now.group, now.lastAdmin)
    }.held()

    override suspend fun ready() {
        now.filterNotNull().first()
    }

    private fun later(what: suspend () -> Unit) {
        parts.app.scope.launch { what() }
    }

    private fun setTimer(seconds: Long) {
        if (timer.value != null) return
        timer.value = seconds
        scope.launch {
            val trouble = parts.through { parts.setTimer(chat, seconds) }
            timer.value = null
            if (trouble != null) nav.say(trouble)
        }
    }

    /** Whoever blocks a group does not stay in it either. */
    private fun block(group: String?) = scope.launch {
        val trouble = parts.through {
            val trouble = if (group != null) parts.groups.edit(group, GroupEdit.Leave()).trouble(parts.words) else null
            if (trouble == null) parts.engine.chatting.block(chat, true)
            trouble
        }
        if (trouble != null) nav.say(trouble)
    }

    private fun leave(group: String) = scope.launch {
        val trouble = parts.through { parts.groups.edit(group, GroupEdit.Leave()).trouble(parts.words) }
        if (trouble != null) nav.say(trouble) else nav.toFirst()
    }

    @Composable
    override fun Show() {
        val shown by now.collectAsStateWithLifecycle()
        val now = shown ?: return
        val details = now.ui
        val ask = rememberAsk()
        val words = parts.words
        val chatting = parts.engine.chatting
        ChatDetailsScreen(details, object : ChatDetailsActions() {
            override fun back() {
                nav.back()
            }

            override fun members() = nav.open(MembersPage(parts, now.group!!))
            override fun group() = nav.open(GroupSettingsPage(parts, now.group!!))
            override fun mute(on: Boolean) = later { chatting.setMuted(chat, if (on) Long.MAX_VALUE else 0) }
            override fun pin(on: Boolean) = later { chatting.pin(chat, on) }
            override fun archive(on: Boolean) = later { chatting.archive(chat, on) }
            override fun timer(on: Boolean) = setTimer(if (on) FOUR_WEEKS else 0)
            override fun duration() = nav.open(DurationPage(parts, chat))
            override fun safetyNumber() = nav.open(SafetyNumberPage(parts, now.person!!))

            override fun block(on: Boolean) = when {
                !on -> later { chatting.block(chat, false) }
                details.belongs -> ask(words.text(R.string.ask_block_group), words.text(R.string.block), details.title) { block(now.group) }
                now.group != null -> ask(words.text(R.string.ask_block, details.title), words.text(R.string.block)) { block(null) }
                else -> ask(words.text(R.string.ask_block, details.title), words.text(R.string.block), words.text(R.string.ask_block_text)) { block(null) }
            }

            override fun leave() {
                if (now.lastAdmin) nav.open(HeirPage(parts, now.group!!))
                else ask(words.text(R.string.ask_leave_group), words.text(R.string.leave), details.title) { leave(now.group!!) }
            }

            override fun delete() = ask(words.text(R.string.ask_delete_chat), words.text(R.string.delete), details.title) {
                later { chatting.clear(chat) }
                nav.toFirst()
            }
        })
    }
}

class DurationPage(parts: Parts, private val chat: Long) : Page(parts) {
    private val timer = parts.live(Table.CHAT) { chatQueries.byId(chat).executeAsOneOrNull()?.timer }.held()
    private val picked = MutableStateFlow<Long?>(null)

    override suspend fun ready() {
        timer.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by timer.collectAsStateWithLifecycle()
        val new by picked.collectAsStateWithLifecycle()
        val chosen = new ?: now ?: return
        // What another device chose may not be among the usual ones.
        val all = (DURATIONS + chosen).filter { it > 0 }.distinct().sorted()
        DurationScreen(all.map { it to parts.words.times.span(it) }, chosen, { nav.back() }) { seconds ->
            if (picked.value != null) return@DurationScreen
            picked.value = seconds
            scope.launch {
                val trouble = parts.through { parts.setTimer(chat, seconds) }
                picked.value = null
                if (trouble != null) nav.say(trouble) else nav.back()
            }
        }
    }
}

class MembersPage(parts: Parts, private val group: String) : Page(parts) {
    private class Now(val people: List<ContactUi>, val self: Long, val admin: Boolean, val canAdd: Boolean)

    private val now = parts.live(Table.PERSON, Table.GRP, Table.MEMBER) { words ->
        val names = Names(this, words)
        val row = grpQueries.byId(group).executeAsOneOrNull() ?: return@live null
        val people = grpQueries.members(group).executeAsList().filter { it.role.isIn }.map {
            ContactUi(it.person, names.of(it.person), if (it.role == Role.ADMIN) words.text(R.string.admin) else null)
        }
        Now(people.sortedBy { it.name.lowercase() }, names.self, row.standing == Standing.ADMIN, row.canAdd)
    }.held()

    override suspend fun ready() {
        now.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val shown by now.collectAsStateWithLifecycle()
        val now = shown ?: return
        MembersScreen(now.people, now.canAdd, { nav.back() }, { nav.open(AddMembersPage(parts, group)) }) { person ->
            if (person == now.self) return@MembersScreen
            if (now.admin) nav.open(MemberPage(parts, group, person)) else scope.launch { openChatWith(parts, person, above = true) }
        }
    }
}

/** What an admin can do with a member. */
class MemberPage(parts: Parts, private val group: String, private val person: Long) : Page(parts) {
    private val changes = GroupChanges(parts, scope, group)
    private val now = combine(
        parts.live(Table.PERSON, Table.MEMBER) { words -> Names(this, words).of(person) to (grpQueries.roleOf(group, person).executeAsOneOrNull() == Role.ADMIN) }, changes.pending,
    ) { (name, admin), pending -> name to (pending.last<GroupEdit.SetAdmin>()?.admin ?: admin) }.held()

    override suspend fun ready() {
        now.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val shown by now.collectAsStateWithLifecycle()
        val (name, admin) = shown ?: return
        val ask = rememberAsk()
        MemberScreen(name, admin, { nav.back() }, { scope.launch { openChatWith(parts, person, above = true) } }, { changes.start(GroupEdit.SetAdmin(person, it)) }) {
            ask(parts.words.text(R.string.ask_remove, name), parts.words.text(R.string.remove)) { changes.start(GroupEdit.Remove(person)) { nav.back() } }
        }
    }
}

/** Compares keys with someone, so that nobody can be in between. */
class SafetyNumberPage(parts: Parts, private val person: Long) : Page(parts) {
    /** There may be no number, but that is only known once it was looked for. */
    private class Looked(val number: SafetyNumber?)

    private val looked = MutableStateFlow<Looked?>(null)
    private val someone = parts.live(Table.PERSON) { words -> Names(this, words).of(person) to personQueries.byId(person).executeAsOne().verified }.held()

    init {
        scope.launch { looked.value = Looked(parts.safety.with(person)) }
    }

    override suspend fun ready() {
        looked.filterNotNull().first()
        someone.filterNotNull().first()
    }

    /** Our code for the other phone to scan, and from there the way to scan theirs. It holds bytes, which a QR code takes as letters of the first 256 signs. */
    private fun showCode(name: String, number: SafetyNumber) = nav.open(
        CodePage(parts, parts.words.text(R.string.safety_code), name, number.code.array.toString(Charsets.ISO_8859_1), bytes = true, parts.words.text(R.string.scan)) {
            nav.open(ScanPage(parts, parts.words.text(R.string.scan_code), onCode = ::compare))
        },
    )

    private suspend fun compare(code: String): String? = when (parts.safety.compare(person, code.toByteArray(Charsets.ISO_8859_1))) {
        true -> {
            parts.engine.chatting.setVerified(person, true)
            nav.say(parts.words.text(R.string.safety_same))
            nav.backTo(this)
            null
        }
        false -> parts.words.text(R.string.safety_differs)
        null -> parts.words.text(R.string.safety_no_code)
    }

    @Composable
    override fun Show() {
        val who by someone.collectAsStateWithLifecycle()
        val found by looked.collectAsStateWithLifecycle()
        val (name, verified) = who ?: return
        val shown = (found ?: return).number
        SafetyNumberScreen(SafetyUi(name, shown?.digits, verified), { nav.back() }, { shown?.let { showCode(name, it) } }) { on ->
            parts.app.scope.launch { parts.engine.chatting.setVerified(person, on) }
        }
    }
}
