// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.CallSignals
import com.serigalan.sotto.core.Calling
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Engine
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.Notices
import com.serigalan.sotto.core.Outcome
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.Sender
import com.serigalan.sotto.core.Times
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.chatOf
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.learnProfileKey
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.self
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.io.File
import java.util.Properties
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import okhttp3.OkHttpClient
import org.signal.libsignal.protocol.IdentityKeyPair

/** A whole Sotto without Android: database, core and encryption, connected to a [FakeSignal]. */
internal class TestPhone(private val test: TestScope, private val server: FakeSignal, val aci: String, number: Int, private val profileKey: Bytes, identity: IdentityKeyPair) {
    private val thread = StandardTestDispatcher(test.testScheduler)
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties().apply { put("foreign_keys", "true") }).also { SottoDb.Schema.create(it) }
    val store = Store(driver, thread, thread)
    val clock = Clock { START + test.currentTime }
    val told = ArrayList<String>()
    private val registration = Random.nextInt(1, 16000)

    /** Which device of its account it is; that changes when it becomes the main one. */
    var number = number
        private set
    val service = server.seenBy(aci) { this.number }
    val keeper = KeyKeeper(service, store, clock)
    private val notices: Notices = object : Notices {
        override fun arrived(message: Long) { told += "arrived" }
        override fun readElsewhere(chat: Long) = Unit
        override fun typing(chat: Long, person: Long, started: Boolean) { told += if (started) "writes" else "rests" }
        override fun calling(from: Sender, person: Long, signals: CallSignals, waited: Long) { calling.received(from, person, signals, waited) }
        override fun groupCall(chat: Long, era: String?) { calling.groupCalled(chat) }
        override fun filesGone() = Unit
    }
    val power = object : Power {
        override fun moment() = Unit
        override val inUse = true
        override suspend fun <T> awake(block: suspend () -> T): T = block()
        override suspend fun sleep(millis: Long) = delay(millis)
    }
    private val folder = java.nio.file.Files.createTempDirectory("phone").toFile()
    val media = MediaFiles(File(folder, "media"))
    val loader = Loader(service, Files(Http("test", OkHttpClient())) { server.files.address }, media, store, clock, File(folder, "work"))
    private val groupServer = GroupServer(service, Http("test", OkHttpClient()), store, clock, server.groups.parameters, server.groups.address, server.groups.generic.publicParams, notices::arrived)
    val post = PostOffice(service, store, Certificate(service, store, clock), clock, groupServer.takeIf { server.crowds })
    val engine = Engine(
        store, media, EnvelopeOpener(clock, server.validator), post,
        loader, clock, power, MutableStateFlow(true), notices, elsewhere = { work ->
            when (work) {
                is Work.LoadFile -> loader.load(work.attachment)
                is Work.ReadGroup -> groupServer.read(work.group, work.told)
                Work.KeepKeys -> keeper.check()
                is Work.TellContacts, is Work.TellProfile -> asked += work
                else -> Unit
            }
            Outcome.Done
        },
    )
    /** Work that only the main device has, for a test to do. */
    val asked = ArrayList<Work>()

    /** Whether this phone talks over the mobile network. */
    var busy = false
    lateinit var voices: ToyEngine
    val calling: Calling = Calling(store, post, CallPost(service, Http("test", OkHttpClient()), groupServer, store, post), clock, Times(clock), notices, { busy }, { engine.jobs.nudge() }) { report ->
        ToyEngine(aci, this.number, server, report).also { voices = it }
    }
    val groups by lazy { GroupEditor(service, groupServer, store, clock) { engine.jobs.nudge() } }
    val finder = Finder(service, store)
    val profile = ProfileEditor(service, store, clock) { engine.jobs.nudge() }
    val fingerprints = Fingerprints(store, Profiles(service, store, clock))
    private val identityKeys = identity
    val account get() = server.accounts.getValue(aci)

    suspend fun start(scope: CoroutineScope): TestPhone {
        store.write {
            this[Account.ACI] = aci
            this[Account.DEVICE] = number.toLong()
            this[Account.PASSWORD] = "secret"
            this[Account.ACI_KEYS] = Bytes(identityKeys.serialize())
            this[Account.ACI_REGISTRATION] = registration.toLong()
            this[Account.PNI] = account.pni
            this[Account.PNI_KEYS] = Bytes(account.pniIdentity.serialize())
            this[Account.PNI_REGISTRATION] = registration.toLong()
            this[Account.NUMBER] = account.number
            this[Account.PROFILE_KEY] = profileKey
            this[Account.SELF] = person(aci, account.pni, account.number)
            personQueries.setKnown(true, self)
        }
        account.devices[number] = FakeSignal.Device(number, registration) { envelope, at -> engine.inbox.keep(envelope, at) }
        keeper.check()
        scope.launch { engine.run() }
        scope.launch { calling.run() }
        return this
    }

    /** Signal has it as another device of the account from now on. */
    fun became(device: Int, registration: Int) {
        number = device
        account.devices[device] = FakeSignal.Device(device, registration) { envelope, at -> engine.inbox.keep(envelope, at) }
    }

    suspend fun chat(with: TestPhone, knowsKey: Boolean = true): Long = store.write {
        val person = person(with.aci)
        personQueries.setKnown(true, person)
        if (knowsKey) learnProfileKey(person, with.profileKey)
        chatWith(person)
    }

    suspend fun group(key: ByteArray, vararg members: TestPhone): Long = store.write {
        val ref = GroupRef(groupId(key)!!, Bytes(key), 1)
        val chat = chatOf(ref)
        grpQueries.setState(1, "Lesekreis", "", false, false, false, null, false, false, Standing.MEMBER, null, ref.id)
        for (member in members) {
            val person = person(member.aci)
            learnProfileKey(person, member.profileKey)
            grpQueries.putMember(ref.id, person, Role.MEMBER, null, 0)
        }
        chat
    }

    suspend fun messages(chat: Long): List<Message> =
        store.read { messageQueries.newest(chat, 100).executeAsList().reversed().map { messageQueries.byId(it.id).executeAsOne() } }

    suspend fun texts(chat: Long): List<String> = messages(chat).filter { it.details.event == null }.map { it.body }
    suspend fun state(message: Long): MessageState = store.read { messageQueries.byId(message).executeAsOne().state }

    companion object {
        const val START = 1_780_000_000_000L

        /** A new account with one device. */
        suspend fun account(test: TestScope, server: FakeSignal, phone: String? = null): TestPhone {
            val identity = IdentityKeyPair.generate()
            val key = FakeSignal.key()
            val aci = FakeSignal.aci()
            server.accounts[aci] = FakeSignal.Account(identity, key.array).apply { number = phone }
            return TestPhone(test, server, aci, 1, key, identity).start(test.backgroundScope)
        }

        /** Another device of the same account. */
        suspend fun device(test: TestScope, server: FakeSignal, of: TestPhone, number: Int): TestPhone {
            val account = server.accounts.getValue(of.aci)
            return TestPhone(test, server, of.aci, number, of.profileKey, account.identity).start(test.backgroundScope)
        }

        /** The account registered anew on another phone: new keys, and nothing of the old device is left. */
        suspend fun again(test: TestScope, server: FakeSignal, of: TestPhone): TestPhone {
            val account = server.accounts.getValue(of.aci)
            account.identity = IdentityKeyPair.generate()
            account.devices.clear()
            return TestPhone(test, server, of.aci, 1, of.profileKey, account.identity).start(test.backgroundScope)
        }
    }
}
