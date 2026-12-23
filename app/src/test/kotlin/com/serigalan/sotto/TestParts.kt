// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.CallEngine
import com.serigalan.sotto.core.CallSignal
import com.serigalan.sotto.core.FindResult
import com.serigalan.sotto.core.Finding
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.GroupEditing
import com.serigalan.sotto.core.GroupLinkResult
import com.serigalan.sotto.core.GroupPreview
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.GroupResult
import com.serigalan.sotto.core.Heard
import com.serigalan.sotto.core.HttpAnswer
import com.serigalan.sotto.core.LinkAnswer
import com.serigalan.sotto.core.LinkEngine
import com.serigalan.sotto.core.LinkStep
import com.serigalan.sotto.core.Linking
import com.serigalan.sotto.core.ProfileEditing
import com.serigalan.sotto.core.ProfileResult
import com.serigalan.sotto.core.Relay
import com.serigalan.sotto.core.SafetyNumber
import com.serigalan.sotto.core.SafetyNumbers
import com.serigalan.sotto.core.Sender
import com.serigalan.sotto.core.Wanted
import com.serigalan.sotto.core.changedProfile
import com.serigalan.sotto.core.changedUsername
import com.serigalan.sotto.core.chatOf
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.self
import com.serigalan.sotto.device.Look
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import kotlinx.coroutines.flow.MutableSharedFlow

/** The app without a connection, but with someone in place of Signal who does at once what is asked for. */
class TestParts(app: App, store: Store) : Parts(app, store) {
    /** It never connects. */
    override fun start() = Unit

    override val devices = TestDevices(store)

    /** How linking this phone goes. */
    val steps = MutableSharedFlow<LinkStep>(extraBufferCapacity = 8)
    override val linking = object : Linking {
        override fun link(name: String) = steps
    }
    val kept = TestBackups()
    override val folderBackups get() = kept
    override val cloudBackups get() = kept

    /** What the camera sees. */
    val seen = MutableSharedFlow<Look>(extraBufferCapacity = 8)
    override fun look() = seen

    /** What was asked of groups, in order. */
    val edits = ArrayList<GroupEdit>()

    /** Set to have the next change go wrong. */
    var trouble: GroupResult? = null

    override val groups = object : GroupEditing {
        override suspend fun edit(group: String, edit: GroupEdit): GroupResult {
            trouble?.let { return it.also { trouble = null } }
            edits += edit
            store.write { apply(group, edit) }
            return GroupResult.DONE
        }

        private fun SottoDb.state(id: String, title: String, about: String, onlyAdmins: Boolean, open: Boolean, asks: Boolean, standing: Standing) =
            grpQueries.setState(1, title, about, onlyAdmins, false, false, null, open, asks, standing, null, id)

        private fun SottoDb.apply(id: String, edit: GroupEdit) {
            val now = grpQueries.byId(id).executeAsOne()
            fun put(title: String = now.title, about: String = now.about, only: Boolean = now.only_admins_write, open: Boolean = now.link_open, asks: Boolean = now.link_asks, standing: Standing = now.standing) =
                state(id, title, about, only, open, asks, standing)
            when (edit) {
                is GroupEdit.Rename -> put(title = edit.title)
                is GroupEdit.Describe -> put(about = edit.text)
                is GroupEdit.OnlyAdminsWrite -> put(only = edit.on)
                is GroupEdit.Link -> put(open = edit.open, asks = edit.asks)
                is GroupEdit.Timer -> chatQueries.setTimer(edit.seconds, 1, chatQueries.byGroup(id).executeAsOne().id)
                is GroupEdit.Add -> for (person in edit.people) grpQueries.putMember(id, person, Role.MEMBER, null, 0)
                is GroupEdit.Remove -> grpQueries.dropMember(id, edit.person)
                is GroupEdit.SetAdmin -> grpQueries.putMember(id, edit.person, if (edit.admin) Role.ADMIN else Role.MEMBER, null, 0)
                is GroupEdit.Approve -> grpQueries.putMember(id, edit.person, Role.MEMBER, null, 0)
                GroupEdit.AcceptInvitation -> put(standing = Standing.MEMBER)
                is GroupEdit.Leave, GroupEdit.Withdraw -> put(standing = Standing.GONE)
                GroupEdit.NewLink -> Unit
            }
        }

        override suspend fun create(title: String, people: List<Long>, timer: Long): Long = store.write {
            val chat = chatOf(GroupRef("new", Bytes(ByteArray(32)), 0))
            state("new", title, "", onlyAdmins = false, open = false, asks = false, standing = Standing.ADMIN)
            grpQueries.putMember("new", self, Role.ADMIN, null, 0)
            for (person in people) grpQueries.putMember("new", person, Role.MEMBER, null, 0)
            chatQueries.touch(app.clock.now(), chat)
            chat
        }

        override suspend fun link(group: String) = "https://signal.group/#$group"

        override suspend fun look(link: String): GroupLinkResult =
            if (link.endsWith("chor")) GroupLinkResult.Found(GroupPreview("Chor", "Wir singen dienstags.", 23, asks = true, waiting = false, chat = null)) else GroupLinkResult.Not.NOT_ACTIVE

        override suspend fun join(link: String): GroupLinkResult = GroupLinkResult.Joined(
            store.write {
                chatOf(GroupRef("chor", Bytes(ByteArray(32)), 0)).also { state("chor", "Chor", "", onlyAdmins = false, open = false, asks = false, standing = Standing.ASKING) }
            },
        )
    }

    override val finding = Finding { wanted ->
        when {
            wanted == Wanted.Username("clara.19") -> FindResult.Found(store.write { person(CLARA).also { personQueries.setUsername("clara.19", it) } })
            wanted == Wanted.Number("+491515550102") -> FindResult.Found(store.write { person(null, "00000000-0000-4000-8000-0000000000ff", "+491515550102") })
            wanted is Wanted.Username && '.' !in wanted.name -> FindResult.Not.WRONG
            else -> FindResult.Not.NOBODY
        }
    }

    override val profile = object : ProfileEditing {
        override suspend fun rename(given: String, family: String): ProfileResult {
            store.write { changedProfile(app.clock.now(), given, family, personQueries.byId(self).executeAsOne().about.orEmpty()) }
            return ProfileResult.DONE
        }

        override suspend fun describe(about: String): ProfileResult {
            store.write { changedProfile(app.clock.now(), this[Account.GIVEN_NAME].orEmpty(), this[Account.FAMILY_NAME].orEmpty(), about) }
            return ProfileResult.DONE
        }

        override suspend fun setUsername(name: String, number: String): ProfileResult {
            if (name == "ada") return ProfileResult.TAKEN
            store.write { changedUsername(app.clock.now(), "$name.${number.ifEmpty { "42" }}", Bytes(ByteArray(48))) }
            return ProfileResult.DONE
        }

        override suspend fun dropUsername(): ProfileResult {
            store.write { changedUsername(app.clock.now(), null, null) }
            return ProfileResult.DONE
        }
    }

    override val safety = object : SafetyNumbers {
        override suspend fun with(person: Long) = SafetyNumber("1234567890".repeat(6), Bytes(ByteArray(70)))
        override suspend fun compare(person: Long, scanned: ByteArray) = true
    }

    /** What the calling engine was told, and the way to report something in its name. */
    val told = java.util.concurrent.CopyOnWriteArrayList<String>()
    lateinit var report: (Heard) -> Unit

    override fun callEngine(report: (Heard) -> Unit): CallEngine = object : CallEngine {
        init {
            this@TestParts.report = report
        }

        override fun call(aci: String) {
            told += "call $aci"
            report(Heard.Starts(aci, 7, outgoing = true))
        }

        override fun proceed(call: Long, relays: List<Relay>) {
            told += "proceed"
        }

        override fun signal(from: Sender, signal: CallSignal, age: Long, theirKey: Bytes, ourKey: Bytes) = Unit
        override fun handedOver(call: Long, done: Boolean) = Unit

        override fun accept(call: Long) {
            told += "accept"
            report(Heard.Moves(TestApp.ADA, Heard.Moves.What.CONNECTED))
        }

        override fun drop(call: Long) = Unit
        override fun hangUp() = report(Heard.Ends(TestApp.ADA, Heard.Why.WE_HUNG_UP))

        override fun mute(on: Boolean) {
            told += "mute $on"
        }

        override fun message(from: Sender, data: Bytes, age: Long) = Unit
        override fun answered(request: Long, answer: HttpAnswer?) = Unit

        override fun open(group: String) {
            told += "open $group"
            report(Heard.Room(Heard.Room.Connected.YES, Heard.Room.Joined.YES))
            report(Heard.Speakers(listOf(Triple(1L, TestApp.ADA, false), Triple(2L, TestApp.GRACE, true))))
        }

        override fun enter() = Unit
        override fun prove(proof: Bytes) = Unit
        override fun members(members: List<Pair<String, Bytes>>) = Unit

        override fun muteThere(on: Boolean) {
            told += "mute there $on"
        }

        override fun ringAll() = Unit
        override fun leave() = report(Heard.RoomEnds(Heard.Why.WE_HUNG_UP))
        override fun declineRing(group: String, ring: Long) = Unit
        override fun peek(group: String, proof: Bytes, members: List<Pair<String, Bytes>>) = Unit
        override fun numberOf(era: String) = era.hashCode().toLong()

        override fun openLink(key: Bytes, admin: Bytes?, pass: Bytes, endorser: Bytes) = Unit
        override fun admit(aci: String, yes: Boolean) = Unit
        override fun remove(device: Long) = Unit
        override val links: LinkEngine get() = links()
    }

    /** What a link holds is told; asking about it would need a connection. */
    private fun links() = object : LinkEngine {
        override fun newKey() = Bytes(ByteArray(16) { 1 })
        override fun newAdminKey() = Bytes(ByteArray(32) { 2 })
        override fun roomOf(key: Bytes) = key
        override fun write(key: Bytes) = "bcdf-ghkm"
        override fun parse(text: String) = if (text == "bcdf-ghkm") newKey() else null
        override suspend fun read(key: Bytes, pass: Bytes) = LinkAnswer.Not.FAILED
        override suspend fun create(key: Bytes, admin: Bytes, ticket: Pair<Bytes, Bytes>, asks: Boolean) = LinkAnswer.Not.FAILED
        override suspend fun rename(key: Bytes, admin: Bytes, pass: Bytes, name: String) = LinkAnswer.Not.FAILED
        override suspend fun setAsks(key: Bytes, admin: Bytes, pass: Bytes, asks: Boolean) = LinkAnswer.Not.FAILED
        override suspend fun delete(key: Bytes, admin: Bytes, pass: Bytes) = false
        override suspend fun count(key: Bytes, pass: Bytes): Int? = null
    }

    companion object {
        const val CLARA = "00000000-0000-4000-8000-00000000000c"
    }
}
