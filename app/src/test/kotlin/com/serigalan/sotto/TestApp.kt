// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Poll
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.util.Properties
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

/** The app with a database in memory that already holds a few chats. It never connects. */
class TestApp : App() {
    override fun store(): Store {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties().apply { put("foreign_keys", "true") })
        SottoDb.Schema.create(driver)
        // One connection for all, so one thread for all as well.
        val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        return Store(driver, thread, thread).also { store -> store.db.transaction { store.db.fill(clock.now()) } }
    }

    override fun parts(store: Store): Parts = TestParts(this, store)

    companion object {
        /** Whether the phone is linked when the app starts. */
        var linked = true

        const val ADA = "00000000-0000-4000-8000-00000000000a"
        const val GRACE = "00000000-0000-4000-8000-00000000000b"
        const val ME = "00000000-0000-4000-8000-000000000001"
        const val GROUP = "group000"
    }

    private fun SottoDb.fill(now: Long) {
        if (!linked) return
        this[Account.ACI] = ME
        this[Account.NUMBER] = "+491515550100"
        this[Account.DEVICE] = 3
        this[Account.PASSWORD] = "secret"
        // Keeps the app from connecting.
        this[Account.SIGNED_OUT] = true
        val me = person(ME, null, "+491515550100")
        this[Account.SELF] = me
        personQueries.setProfile("Emma Meier", null, 1, me)
        val ada = person(ADA).also { personQueries.setContact("Ada Lovelace", null, true, it) }
        val grace = person(GRACE).also { personQueries.setContact("Grace Hopper", null, true, it) }

        val withAda = chatWith(ada)
        say(withAda, me, true, now - 7_200_000, "Bleibt es beim Spaziergang?", MessageState.READ)
        say(withAda, ada, false, now - 3_600_000, "Ja. Um zehn am Tor?", unread = true)

        grpQueries.add(GROUP, ByteArray(32), Standing.MEMBER)
        grpQueries.setState(1, "Lesekreis", "", false, false, false, null, false, false, Standing.MEMBER, null, GROUP)
        for ((person, role) in listOf(me to Role.MEMBER, ada to Role.ADMIN, grace to Role.MEMBER)) grpQueries.putMember(GROUP, person, role, null, 0)
        chatQueries.add(null, GROUP)
        val group = chatQueries.lastId().executeAsOne()
        event(group, ada, now - 90_000_000, Event.Timer(604_800))
        say(group, grace, false, now - 86_400_000, "Ich bringe Kaffee mit")
        chatQueries.setTimer(604_800, 1, group)
        messageQueries.add(
            group, ada, false, now - 86_300_000, now, MessageKind.POLL, MessageState.RECEIVED, "Was lesen wir?",
            Details(poll = Poll(listOf("Emma", "Middlemarch"), several = false)), false, 0, null, null,
        )
        messageQueries.vote(messageQueries.lastId().executeAsOne(), grace, 1, "1")
    }

    private fun SottoDb.say(chat: Long, author: Long, mine: Boolean, at: Long, text: String, state: MessageState = MessageState.RECEIVED, unread: Boolean = false) {
        messageQueries.add(chat, author, mine, at, at, MessageKind.TEXT, state, text, Details.NONE, unread, 0, null, null)
        chatQueries.touch(at, chat)
    }

    private fun SottoDb.event(chat: Long, author: Long, at: Long, event: Event) {
        messageQueries.add(chat, author, false, at, at, MessageKind.EVENT, MessageState.RECEIVED, "", Details(event = event), false, 0, null, null)
        chatQueries.touch(at, chat)
    }
}
