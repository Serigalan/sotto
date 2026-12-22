// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.util.Properties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime

/** Stands in for Signal between phones of a test: passes contents on without any encryption. */
class Exchange(private val test: TestScope) {
    val phones = ArrayList<Phone>()
    private val letters = ArrayList<Letter>()

    /** What is to go wrong next with sending to someone, instead of delivering. */
    val trouble = HashMap<String, ArrayDeque<Sent>>()

    val clock = Clock { 1_000_000 + test.currentTime }

    fun phone(name: String, device: Int = 1) = Phone(this, test, name, device).also { phones += it }

    suspend fun deliver(from: Phone, to: String, content: Content, sentAt: Long): Sent {
        trouble[to]?.removeFirstOrNull()?.let { return it }
        val letter = Letter(Sender(from.name, from.device), sentAt, clock.now(), content, sealed = true, profileKey = Bytes(ByteArray(32) { from.name.hashCode().toByte() }))
        letters += letter
        for (phone in phones) if (phone.name == to && phone !== from) phone.inbox.keep(byteArrayOf((letters.size - 1).toByte()), clock.now())
        return Sent.Done(sealed = true)
    }

    fun letter(envelope: ByteArray): Opened = Opened.Read(letters[envelope[0].toInt() and 255])

    fun post(from: Phone) = object : Post {
        override suspend fun toPerson(aci: String, content: Content, sentAt: Long, how: How) = deliver(from, aci, content, sentAt)
        override suspend fun toGroup(group: GroupRef, acis: List<String>, content: Content, sentAt: Long, how: How) = acis.associateWith { deliver(from, it, content, sentAt) }
        override suspend fun toOwnDevices(content: SyncContent, sentAt: Long) = deliver(from, from.name, content, sentAt)
        override suspend fun again(request: Unopened, from: Sender) = Sent.Done(false)
    }
}

/** The core of a phone, linked to an account named [name]. */
class Phone(val exchange: Exchange, test: TestScope, val name: String, val device: Int) {
    private val thread = StandardTestDispatcher(test.testScheduler)
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties().apply { put("foreign_keys", "true") }).also { SottoDb.Schema.create(it) }
    val store = Store(driver, thread, thread)
    val online = MutableStateFlow(true)
    val told = ArrayList<String>()
    private val times = Times(exchange.clock)
    private val notices = object : Notices {
        override fun arrived(message: Long) { told += "arrived" }
        override fun readElsewhere(chat: Long) { told += "read" }
        override fun typing(chat: Long, person: Long, started: Boolean) { told += "typing $started" }
        override fun calling(from: Sender, person: Long, signals: CallSignals, sentAt: Long, serverAt: Long) { told += "call" }
        override fun groupCall(chat: Long, era: String?) = Unit
        override fun filesGone() = Unit
    }
    private val power = object : Power {
        override suspend fun <T> awake(block: suspend () -> T): T = block()
        override suspend fun sleep(millis: Long) = kotlinx.coroutines.delay(millis)
    }
    private val sending = Sending(store, exchange.post(this), { null }, exchange.clock, times)
    private val jobs = Jobs(store, exchange.clock, power, online) { work, _ ->
        when (work) {
            is Work.Message -> sending.message(work)
            is Work.Say -> sending.say(work)
            is Work.Receipts -> sending.receipts(work)
            is Work.Tell -> sending.tell(work)
            is Work.AskAgain -> sending.askAgain(work)
            is Work.SendAgain -> sending.sendAgain(work)
            else -> Outcome.Done
        }
    }
    val inbox = Inbox(store, { _, envelope, _ -> exchange.letter(envelope) }, exchange.clock, notices, jobs::nudge)
    val chatting = Chatting(store, exchange.clock, times, notices, jobs::nudge)
    private val expiry = Expiry(store, exchange.clock, power, notices)

    suspend fun start(scope: CoroutineScope): Phone {
        store.write {
            this[Account.ACI] = name
            this[Account.PASSWORD] = "secret"
            this[Account.DEVICE] = device.toLong()
            this[Account.SELF] = person(name)
            personQueries.setKnown(true, self)
        }
        scope.launch { inbox.run() }
        scope.launch { jobs.run(this) }
        scope.launch { expiry.run() }
        return this
    }

    suspend fun chat(with: String, known: Boolean = true): Long = store.write {
        val person = person(with)
        personQueries.setKnown(known, person)
        chatWith(person)
    }

    suspend fun group(id: String, vararg members: String, admin: String = members.first()): Long = store.write {
        val chat = chatOf(GroupRef(id, Bytes(ByteArray(32)), 1))
        grpQueries.setState(1, id, "", false, false, false, null, false, false, if (admin == name) Standing.ADMIN else Standing.MEMBER, null, id)
        for (member in members) grpQueries.putMember(id, person(member), if (member == admin) Role.ADMIN else Role.MEMBER, null, 0)
        chat
    }

    suspend fun messages(chat: Long): List<Message> = store.read { messageQueries.newest(chat, 100).executeAsList().reversed().map { messageQueries.byId(it.id).executeAsOne() } }
    suspend fun texts(chat: Long): List<String> = messages(chat).filter { it.details.event == null }.map { it.body }
    suspend fun last(chat: Long): Message = messages(chat).last { it.details.event == null }
    suspend fun state(message: Long): MessageState = store.read { messageQueries.byId(message).executeAsOne().state }
    suspend fun waiting(): Int = store.read { wireQueries.heads().executeAsList().size }
}
