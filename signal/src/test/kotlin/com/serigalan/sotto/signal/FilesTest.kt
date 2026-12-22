// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.NewFile
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.person
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.store.Attachment
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Files between phones, over file servers made up for the test. */
@OptIn(ExperimentalCoroutinesApi::class)
class FilesTest {
    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }

    /** Files go over a real connection, which takes real time. */
    private suspend fun TestScope.until(what: String, done: suspend () -> Boolean) {
        repeat(3_000) {
            runCurrent()
            if (done()) return
            Thread.sleep(10)
        }
        throw AssertionError("did not happen: $what")
    }

    private suspend fun TestPhone.files(message: Long): List<Attachment> = store.read { attachmentQueries.of(message).executeAsList() }

    @Test fun aPhotoArrivesAsItWasSent() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        for ((i, cdn) in listOf(3, 2).withIndex()) {
            server.files.cdn = cdn
            val photo = Random(cdn).nextBytes(200_000)
            val file = NewFile(ada.media.keep(photo.inputStream()), AttachmentKind.PHOTO, "image/jpeg", null, 800, 600)
            val sent = ada.engine.chatting.write(toBen, "Schau", files = listOf(file))
            until("sent over $cdn") { ada.state(sent) == MessageState.DELIVERED }
            until("loaded") { ben.messages(toAda).size == i + 1 && ben.files(ben.messages(toAda)[i].id).singleOrNull()?.state == AttachmentState.HERE }
            val message = ben.messages(toAda)[i]
            val here = ben.files(message.id).single()
            assertEquals("Schau", message.body)
            assertEquals(listOf(AttachmentKind.PHOTO, 800L, 600L), listOf(here.kind, here.width, here.height))
            assertArrayEquals(photo, ben.media.open(here.file_!!, here.file_key!!, here.size).use { it.readBytes() })
            // Signal only ever had the encrypted file, the same that lies on both phones.
            assertArrayEquals(server.files.kept.getValue("file${i + 1}").toByteArray(), ben.media.file(here.file_!!).readBytes())
        }
    }

    @Test fun aLongTextArrivesWhole() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        val text = (1..400).joinToString(" ") { "Wörter$it" }
        val sent = ada.engine.chatting.write(toBen, text)
        assertEquals(text, ada.messages(toBen).single().body)
        until("whole") { ben.messages(toAda).singleOrNull()?.body == text }
        // It is a text, not a file.
        assertTrue(ben.files(ben.messages(toAda).single().id).isEmpty())
        until("sent") { ada.state(sent) == MessageState.DELIVERED }
        ada.engine.chatting.edit(sent, "Nur noch kurz", Details.NONE)
        until("shorter") { ben.messages(toAda).single().body == "Nur noch kurz" }
        ada.engine.chatting.edit(sent, "$text und mehr", Details.NONE)
        until("longer") { ben.messages(toAda).single().body == "$text und mehr" }
    }

    @Test fun aPhotoForOneLookIsGoneAfterIt() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        val file = NewFile(ada.media.keep(ByteArray(5_000).inputStream()), AttachmentKind.PHOTO, "image/jpeg")
        ada.engine.chatting.write(toBen, "", files = listOf(file), viewOnce = true)
        until("loaded") { ben.messages(toAda).singleOrNull()?.let { ben.files(it.id).single().state == AttachmentState.HERE } == true }
        val message = ben.messages(toAda).single()
        assertEquals(0L, message.viewed)
        ben.engine.chatting.viewed(message.id)
        assertEquals(1L, ben.messages(toAda).single().viewed)
        ben.files(message.id).single().let { assertEquals(AttachmentState.GONE, it.state); assertNull(it.file_); assertNull(it.remote) }
        runCurrent()
        // Looking a second time does nothing.
        ben.engine.chatting.viewed(message.id)
    }

    @Test fun whatIsForwardedKeepsItsFiles() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        val photo = Random(9).nextBytes(3_000)
        val notes = ada.store.write { chatWith(person(ada.aci)) }
        val first = ada.engine.chatting.write(notes, "Fürs Album", files = listOf(NewFile(ada.media.keep(photo.inputStream()), AttachmentKind.PHOTO, "image/png")))
        val missing = ada.engine.chatting.forward(listOf(first), listOf(toBen)) { it.body to Details.NONE }
        assertEquals(0, missing)
        until("arrived") { ben.messages(toAda).singleOrNull()?.let { ben.files(it.id).single().state == AttachmentState.HERE } == true }
        val here = ben.files(ben.messages(toAda).single().id).single()
        assertArrayEquals(photo, ben.media.open(here.file_!!, here.file_key!!, here.size).use { it.readBytes() })
    }

    @Test fun aFileThatIsGoneOnTheServerIsMarkedSo() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        // Larger files wait until someone wants them; by then this one is gone.
        val file = NewFile(ada.media.keep(ByteArray(11_000_000).inputStream()), AttachmentKind.FILE, "application/pdf", "Plan.pdf")
        ada.engine.chatting.write(toBen, "", files = listOf(file))
        until("arrived") { ben.messages(toAda).isNotEmpty() }
        val offered = ben.files(ben.messages(toAda).single().id).single()
        assertEquals(AttachmentState.OFFERED to "Plan.pdf", offered.state to offered.name)
        server.files.kept.clear()
        ben.engine.chatting.load(offered.id)
        until("gone") { ben.files(offered.message).single().state == AttachmentState.GONE }
        assertFalse(ben.media.file("x").exists())
    }
}
