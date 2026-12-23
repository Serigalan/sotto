// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.AddStep
import com.serigalan.sotto.core.Ask
import com.serigalan.sotto.core.ContactsCopy
import com.serigalan.sotto.core.MainResult
import com.serigalan.sotto.core.News
import com.serigalan.sotto.core.Outcome
import com.serigalan.sotto.core.Post
import com.serigalan.sotto.core.Sent
import com.serigalan.sotto.core.SyncContent
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.isMain
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.model.Event
import java.net.URLEncoder
import java.util.Base64
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okio.buffer
import okio.source
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.SvrKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.provisioning.v1.RecvProvisionCiphertextState
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.ContactDetails
import org.whispersystems.signalservice.internal.push.ProvisionMessage

/** Becoming the main device of an account, and what the main device does for the others. */
@OptIn(ExperimentalCoroutinesApi::class)
class DevicesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val pool = AccountEntropyPool.generate()
    private val key = SvrKey(AccountEntropyPool.deriveSvrKey(pool))

    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }

    private fun others(phone: TestPhone, post: Post = phone.post) = OtherDevices(
        phone.service, { MainResult.FAILED }, Archiver(phone.store, phone.power, "Sotto test", EmptyCoroutineContext), phone.loader, post, phone.store, phone.media, phone.clock, phone.power, temporary.newFolder(), phone.post::notAlone,
    )

    /** The server when an account registers anew: whoever has the recovery key may, all devices are gone then, and so is what they had told. */
    private inner class Registry(private val server: FakeSignal, private val phone: TestPhone) : Registrar {
        var lock: String? = null
        var silent = 0
        var refuse: Registered? = null
        val passwords = ArrayList<String>()

        override suspend fun register(new: NewDevice, claim: Claim): Registered {
            refuse?.let { return it }
            if (!claim.recovery.contentEquals(key.deriveRegistrationRecoveryPassword())) return Registered.Refused
            if (lock != null && claim.lock != lock) return Registered.Locked
            val account = server.accounts.getValue(new.aci)
            assertArrayEquals(ProfileKey(account.profileKey).deriveAccessKey(), claim.access)
            for ((signed, by) in listOf(new.signed to account.identity, new.pniSigned!! to account.pniIdentity)) assertTrue(by.publicKey.publicKey.verifySignature(signed.keyPair.publicKey.serialize(), signed.signature))
            for ((last, by) in listOf(new.lastResort to account.identity, new.pniLastResort!! to account.pniIdentity)) assertTrue(by.publicKey.publicKey.verifySignature(last.keyPair.publicKey.serialize(), last.signature))
            passwords += new.password
            account.devices.clear()
            account.hasProfile = false
            account.profile = Profile("", "", "", "", null, null, null, emptyList())
            account.formerly = account.username?.let { it to account.usernameLink!!.first }
            account.username = null
            phone.became(1, new.registration)
            account.devices.getValue(1).keys.let { keys ->
                keys.getValue(org.signal.libsignal.protocol.ServiceId.Kind.ACI).apply { signed = new.signed; lastResort = new.lastResort }
                keys.getValue(org.signal.libsignal.protocol.ServiceId.Kind.PNI).apply { signed = new.pniSigned; lastResort = new.pniLastResort }
            }
            if (silent > 0) {
                silent--
                return Registered.Later()
            }
            return Registered.Done(account.pni, account.number, null)
        }
    }

    @Test fun aLinkedPhoneBecomesTheMainDevice() = runTest {
        val server = server()
        val old = TestPhone.account(this, server, "+491510000001")
        val phone = TestPhone.device(this, server, old, 3)
        val ben = TestPhone.account(this, server)
        val withBen = phone.chat(ben)
        val withUs = ben.chat(old)
        phone.engine.chatting.write(withBen, "vorher")
        ben.engine.chatting.write(withUs, "auch vorher")
        delay(60_000)
        assertEquals(listOf("vorher", "auch vorher"), phone.texts(withBen))
        val username = Username("emma.07")
        val link = username.generateLink()
        old.account.profile = Profile("Emma", "Woodhouse", "liest", "📚", "https://cdn.signal.org/profiles/x", true, null, listOf("badge"))
        old.account.username = username
        val handle = java.util.UUID.randomUUID()
        old.account.usernameLink = handle to link.encryptedUsername
        phone.store.write {
            this[Account.POOL] = pool
            this[Account.USERNAME] = "emma.07"
            this[Account.USERNAME_LINK] = com.serigalan.sotto.core.Bytes(link.entropy + ByteArray(16))
        }
        val registry = Registry(server, phone)
        var away = 0
        val main = MainDevice(phone.service, registry, phone.store, phone.clock, { away++; it() }) { phone.engine.jobs.nudge() }
        assertEquals(MainResult.DONE, main.become(null))
        assertEquals(1, away)
        assertEquals(MainResult.DONE, main.become(null))
        phone.store.read {
            assertTrue(isMain)
            assertEquals(registry.passwords.single(), this[Account.PASSWORD])
        }
        delay(60_000)
        assertEquals(setOf(1), phone.account.devices.keys)
        assertTrue("one-time keys are there again", phone.account.devices.getValue(1).own.plain.size >= 100)

        // Everyone goes on writing, and nobody hears of a new safety number.
        phone.engine.chatting.write(withBen, "nachher")
        ben.engine.chatting.write(withUs, "auch nachher")
        delay(60_000)
        assertEquals(listOf("vorher", "auch vorher", "nachher", "auch nachher"), phone.texts(withBen))
        assertEquals(setOf("vorher", "auch vorher", "nachher", "auch nachher"), ben.texts(withUs).toSet())
        assertTrue(ben.messages(withUs).none { it.details.event is Event.NewKey } && phone.messages(withBen).none { it.details.event is Event.NewKey })

        // Signal had forgotten the profile and the username; both are there again, and so is the link.
        assertTrue(Work.TellProfile in phone.asked)
        assertTrue(main.tellProfile() is Reply.Ok)
        assertEquals("Emma Woodhouse liest 📚 https://cdn.signal.org/profiles/x true [badge]", phone.account.profile.run { "$givenName $familyName $about $aboutEmoji $avatar $phoneNumberSharing $badgeIds" })
        assertEquals("emma.07", phone.account.username?.username)
        assertEquals("emma.07", Username.fromLink(Username.UsernameLink(link.entropy, phone.account.usernameLink!!.second)).username)
        assertArrayEquals(link.entropy, phone.store.read { this[Account.USERNAME_LINK]!!.array.copyOf(32) })
        assertEquals(handle, phone.account.usernameLink!!.first)

        // Now and then Signal gets what the account can be registered with again.
        assertTrue(main.keepRecoverable() is Reply.Ok)
        assertArrayEquals(key.deriveRegistrationRecoveryPassword(), phone.account.recovery)
        phone.account.recovery = null
        main.keepRecoverable()
        assertNull(phone.account.recovery)
        delay(15 * 86_400_000L)
        main.keepRecoverable()
        assertTrue(phone.account.recovery != null)
    }

    @Test fun aLostAnswerDoesNotLoseTheAccount() = runTest {
        val server = server()
        val old = TestPhone.account(this, server, "+491510000001")
        val phone = TestPhone.device(this, server, old, 2)
        phone.store.write { this[Account.POOL] = pool }
        val registry = Registry(server, phone).apply { silent = 3 }
        val main = MainDevice(phone.service, registry, phone.store, phone.clock, { it() }) { phone.engine.jobs.nudge() }
        assertEquals(MainResult.OFFLINE, main.become(null))
        assertTrue(main.isUnderWay())
        assertTrue(phone.store.read { !isMain })
        // The connection finds out that the old device is gone, and it is asked once more with the same keys.
        assertEquals(MainResult.DONE, MainDevice(phone.service, registry, phone.store, phone.clock, { it() }) { phone.engine.jobs.nudge() }.register(null))
        assertEquals(1, registry.passwords.toSet().size)
        assertEquals(registry.passwords.last(), phone.store.read { this[Account.PASSWORD] })
        assertTrue(phone.store.read { isMain })
    }

    @Test fun refusalsLeaveEverythingAsItWas() = runTest {
        val server = server()
        val old = TestPhone.account(this, server, "+491510000001")
        val phone = TestPhone.device(this, server, old, 2)
        val registry = Registry(server, phone)
        val main = MainDevice(phone.service, registry, phone.store, phone.clock, { it() }) { phone.engine.jobs.nudge() }
        assertEquals(MainResult.NO_KEY, main.become(null))
        phone.store.write { this[Account.POOL] = AccountEntropyPool.generate() }
        assertEquals(MainResult.REFUSED, main.become(null))
        phone.store.write { this[Account.POOL] = pool }
        for ((answer, result) in listOf(Registered.NeedsCode to MainResult.NEEDS_CODE, Registered.Later(5) to MainResult.TOO_OFTEN, Registered.No("x") to MainResult.FAILED, Registered.Locked to MainResult.LOCKED)) {
            registry.refuse = answer
            assertEquals(result, main.become(null))
            assertTrue(!main.isUnderWay())
        }
        assertEquals(2, phone.number)
        assertEquals(setOf(1, 2), phone.account.devices.keys)
        // Whoever has set a lock keeps it, and the recovery key opens it.
        registry.refuse = null
        registry.lock = key.deriveRegistrationLock().joinToString("") { "%02x".format(it) }
        assertEquals(MainResult.DONE, main.become(null))
    }

    /** A device that waits to be let in: the address of its code, and what it was sent. */
    private class Newcomer(server: FakeSignal, abilities: String) {
        private val keys = RecvProvisionCiphertextState.generate()
        var message: ProvisionMessage? = null
        private fun part(text: String) = URLEncoder.encode(text, "UTF-8")
        val url = "sgnl://linkdevice?uuid=${part("pla+ce")}&pub_key=${part(Base64.getEncoder().encodeToString(keys.publicKey.serialize()))}&capabilities=$abilities"

        init {
            server.linking.waiting["pla+ce"] = { envelope ->
                message = ProvisionMessage.ADAPTER.decode(keys.decryptEnvelope(envelope))
                server.linking.linked = 2 to 77
            }
        }
    }

    @Test fun aNewDeviceIsLetInAndTakesOverTheHistory() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server, "+491510000001")
        phone.store.write {
            this[Account.POOL] = pool
            FullPhone(this, phone.media, phone.clock.now()).fill()
        }
        val newcomer = Newcomer(server, "backup5,nopni")
        assertEquals(listOf(AddStep.Linking, AddStep.Copying(), AddStep.Done), others(phone).add(newcomer.url, history = true).toList())
        val message = newcomer.message!!
        assertEquals(phone.aci, aciOf(message.aciBinary, message.aci))
        assertEquals("secret code" to pool, message.provisioningCode to message.accountEntropyPool)
        assertEquals("+491510000001", message.number)
        phone.store.read {
            assertArrayEquals(IdentityKeyPair(this[Account.ACI_KEYS]!!.array).privateKey.serialize(), message.aciIdentityKeyPrivate!!.toByteArray())
            assertArrayEquals(IdentityKeyPair(this[Account.PNI_KEYS]!!.array).privateKey.serialize(), message.pniIdentityKeyPrivate!!.toByteArray())
            assertArrayEquals(this[Account.PROFILE_KEY]!!.array, message.profileKey!!.toByteArray())
        }
        val other = TestPhone.device(this, server, phone, 2)
        other.store.write { this[Account.HISTORY_KEY] = message.ephemeralBackupKey!!.kept() }
        val history = History(other.service, Files(Http("test", OkHttpClient())) { server.files.address }, Restorer(other.store, other.clock, other.power), other.store, other.clock, temporary.newFolder())
        assertEquals(Outcome.Done, history.run())
        assertEquals(phone.store.read { chatQueries.overview().executeAsList().map { it.title } }, other.store.read { chatQueries.overview().executeAsList().map { it.title } })

        // It is in the list with its name, and out of it again.
        other.account.devices.getValue(2).name = DeviceNames.encrypt("Signal Desktop", phone.account.identity.publicKey)
        assertEquals(listOf(2 to "Signal Desktop"), others(phone).others()!!.map { it.number to it.name })
        assertTrue(others(phone).remove(2))
        assertEquals(emptyList<Int>(), others(phone).others()!!.map { it.number })
    }

    /** The files of messages, with where the new device would find them. */
    private suspend fun placesOf(phone: TestPhone) = phone.store.read {
        attachmentQueries.hereLatestFirst().executeAsList().map { AttachmentPointer.ADAPTER.decode(it.remote!!) }
    }

    @Test fun filesThatSignalHasForgottenAreBroughtThereAgain() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server, "+491510000001")
        val start = phone.clock.now()
        phone.store.write { FullPhone(this, phone.media, start).fill() }
        val before = placesOf(phone)
        assertEquals(2, before.size)
        // They are young enough: nothing is brought a second time.
        others(phone).add(Newcomer(server, "backup5,nopni").url, history = true).toList()
        assertEquals(before, placesOf(phone))

        delay(41L * 24 * 3_600_000)
        val steps = others(phone).add(Newcomer(server, "backup5,nopni").url, history = true).toList()
        assertEquals(listOf(AddStep.Linking, AddStep.Copying(), AddStep.Copying(0, 2), AddStep.Done), steps)
        val after = placesOf(phone)
        assertTrue(after.all { it.uploadTimestamp!! > start && server.files.kept.containsKey(it.cdnKey!!) })
        // The key stays, since the file lies here encrypted with it.
        assertEquals(before.map { it.key }, after.map { it.key })
    }

    @Test fun aHistoryThatIsCalledOffIsNotWaitedFor() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server, "+491510000001")
        phone.store.write { FullPhone(this, phone.media, phone.clock.now()).fill() }
        assertEquals(AddStep.Copying(), others(phone).add(Newcomer(server, "backup5,nopni").url, history = true).first { it is AddStep.Copying })
        assertEquals("""{"error":"CONTINUE_WITHOUT_UPLOAD"}""", server.linking.transfer)
    }

    @Test fun whatDoesNotWorkIsNamed() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server)
        val others = others(phone)
        assertEquals(listOf(AddStep.Failed.NO_CODE), others.add("https://signal.org", false).toList())
        assertEquals(listOf(AddStep.Failed.NO_CODE), others.add("sgnl://linkdevice?uuid=a&pub_key=AAAA", false).toList())
        val newcomer = Newcomer(server, "")
        server.linking.refuse = 411
        assertEquals(AddStep.Failed.TOO_MANY_DEVICES, others.add(newcomer.url, true).toList().last())
        server.linking.refuse = null
        server.linking.waiting.clear()
        assertEquals(AddStep.Failed.EXPIRED, others.add(newcomer.url, true).toList().last())
        // One that cannot take over a history is linked without it.
        assertEquals(listOf(AddStep.Linking, AddStep.Done), others.add(Newcomer(server, "").url, true).toList())
        assertNull(server.linking.transfer)
        // Without a phone number only those come in that know such accounts.
        phone.store.write { this[Account.PNI_KEYS] = null }
        assertEquals(AddStep.Failed.OUTDATED, others.add(Newcomer(server, "backup5").url, true).toList().last())
    }

    @Test fun theMainDeviceAnswersWhatOthersAsk() = runTest {
        val server = server()
        val phone = TestPhone.account(this, server, "+491510000001")
        phone.store.write {
            this[Account.POOL] = pool
            FullPhone(this, phone.media, phone.clock.now()).fill()
        }
        val other = TestPhone.device(this, server, phone, 2)
        other.store.write { for (what in Ask.What.entries) todo(Work.Tell(News.Wanted(what)), other.clock.now()) }
        other.engine.jobs.nudge()
        delay(60_000)
        assertEquals(pool, other.store.read { this[Account.POOL] })
        assertEquals(1, other.store.read { personQueries.blocked().executeAsList().size })
        assertEquals(listOf<Work>(Work.TellContacts), phone.asked)
        val told = ArrayList<SyncContent>()
        val post = object : Post by phone.post {
            override suspend fun toOwnDevices(content: SyncContent, sentAt: Long): Sent { told += content; return Sent.Done(false) }
        }
        assertEquals(Outcome.Done, others(phone, post).tellContacts(1))
        val pointer = AttachmentPointer.ADAPTER.decode((told.single() as ContactsCopy).remote.array)
        val file = temporary.newFile().apply { writeBytes(server.files.kept.getValue(pointer.cdnKey!!).toByteArray()) }
        val kept = phone.media.take(file, pointer.key!!.toByteArray(), pointer.size!!.toLong(), pointer.digest!!.toByteArray(), null)!!
        val list = phone.media.open(kept.name, kept.key.array, kept.size).source().buffer().use { from ->
            generateSequence { if (from.exhausted()) null else ContactDetails.ADAPTER.decode(from.readByteArray(ArchiveFile.size(from).toLong())) }.toList()
        }
        assertTrue("Adi" in list.map { it.name })
        assertNotEquals(0, list.first { it.name == "Adi" }.expireTimer)
    }
}
