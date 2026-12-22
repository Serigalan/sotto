// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.store

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties().apply { put("foreign_keys", "true") })
        .also { SottoDb.Schema.create(it) }
    private val store = Store(driver, Dispatchers.Default.limitedParallelism(1), Dispatchers.Default)

    private fun SottoDb.person(name: String): Long {
        personQueries.add(aci = name, pni = null, number = null)
        val id = personQueries.lastId().executeAsOne()
        personQueries.setProfile(name, null, 1, id)
        return id
    }

    private fun SottoDb.chat(person: Long): Long {
        chatQueries.add(person, null)
        return chatQueries.lastId().executeAsOne()
    }

    private fun SottoDb.message(chat: Long, author: Long, at: Long, body: String, unread: Boolean = false, details: Details = Details.NONE): Long {
        messageQueries.add(chat, author, false, at, at, MessageKind.TEXT, MessageState.RECEIVED, body, details, unread, 0, null, null)
        val id = messageQueries.lastId().executeAsOne()
        chatQueries.touch(at, chat)
        return id
    }

    @Test fun theListHasPinnedChatsFirstThenTheLatest() = runBlocking {
        store.write {
            val chats = listOf("Ada", "Ben", "Cem", "Dora").map { chat(person(it)) }
            chats.forEachIndexed { i, chat -> message(chat, i + 1L, 100L + i, "Hallo $i", unread = i == 3) }
            chatQueries.setPinned(2, chats[0])
            chatQueries.setPinned(1, chats[1])
        }
        val list = store.rows { chatQueries.overview() }.first()
        assertEquals(listOf("Ben", "Ada", "Dora", "Cem"), list.map { it.title })
        assertEquals(listOf(0L, 0L, 1L, 0L), list.map { it.unread })
        // Archiving takes a chat out of the pinned ones.
        store.write { chatQueries.setArchived(true, list[0].id) }
        assertNull(store.read { chatQueries.byId(list[0].id).executeAsOne().pinned })
    }

    @Test fun aChatWithoutMessagesIsAChatToo() = runBlocking {
        val chat = store.write { chat(person("Ada")).also { chatQueries.touch(5, it) } }
        store.read {
            assertNull(chatQueries.row(chat).executeAsOne().last_message)
            val line = chatQueries.overview().executeAsOne()
            assertNull(line.kind)
            assertEquals("Ada", line.title)
        }
    }

    @Test fun searchFindsPartsOfWordsAndForgetsWhatIsGone() = runBlocking {
        fun SottoDb.find(text: String) = messageQueries.find("\"$text\"", 10).executeAsList().map { messageQueries.byId(it.id).executeAsOne().body }
        store.write {
            val ada = person("Ada")
            val chat = chat(ada)
            val first = message(chat, ada, 1, "Treffen am Bahnhof")
            message(chat, ada, 2, "Bis gleich")
            assertEquals(listOf("Treffen am Bahnhof"), find("hnho"))
            messageQueries.setText("Treffen im Café", Details.NONE, 3, first)
            assertTrue(find("hnho").isEmpty())
            assertEquals(listOf("Treffen im Café"), find("café"))
            messageQueries.drop(first)
            assertTrue(find("café").isEmpty())
        }
    }

    @Test fun aMessageIsFoundByEveryTimeItWasEdited() = runBlocking {
        store.write {
            val ada = person("Ada")
            val id = message(chat(ada), ada, 10, "Hallo")
            messageQueries.addRevision(id, 20)
            messageQueries.addRevision(id, 30)
            for (at in listOf(10L, 20L, 30L)) assertEquals(id, messageQueries.named(ada, at).executeAsOne().id)
            assertNull(messageQueries.named(ada, 40).executeAsOneOrNull())
        }
    }

    @Test fun detailsSurviveAndEverythingOfAChatGoesWithIt() = runBlocking {
        val details = Details(event = Event.Call(video = true, result = CallResult.MISSED))
        store.write {
            val ada = person("Ada")
            val chat = chat(ada)
            val id = message(chat, ada, 1, "", details = details)
            assertEquals(details, messageQueries.byId(id).executeAsOne().details)
            messageQueries.react(id, ada, "👍", 2)
            messageQueries.clear(chat)
            assertTrue(messageQueries.reactions(id).executeAsList().isEmpty())
        }
    }

    @Test fun aFailedChangeLeavesNothingBehind() = runBlocking {
        runCatching {
            store.write {
                person("Ada")
                error("no")
            }
        }
        assertNull(store.read { personQueries.byAci("Ada").executeAsOneOrNull() })
    }

    @Test fun liveReadsComeAgainWhenTheirTablesChange() = runBlocking {
        val chat = store.write { chat(person("Ada")) }
        val seen = Channel<Long>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.Default) {
            store.live(Table.MESSAGE) { messageQueries.newerThan(chat, 0).executeAsOne() }.collect(seen::send)
        }
        assertEquals(0L, withTimeout(5_000) { seen.receive() })
        store.write { message(chat, 1, 10, "eins") }
        assertEquals(1L, withTimeout(5_000) { seen.receive() })
        // Nothing comes when the outcome is the same, or when another table changed.
        store.write { chatQueries.setMuted(5, chat) }
        store.write { messageQueries.setState(MessageState.READ, 1) }
        store.write { message(chat, 1, 20, "zwei") }
        assertEquals(2L, withTimeout(5_000) { seen.receive() })
        watching.cancel()
    }

    @Test fun everyTableThatCanBeWatchedExists() {
        val names = driver.executeQuery(null, "SELECT name FROM sqlite_master WHERE type = 'table'", { cursor ->
            QueryResult.Value(buildSet { while (cursor.next().value) add(cursor.getString(0)) })
        }, 0).value
        for (table in Table.entries) assertTrue(table.name, table.name.lowercase() in names)
    }
}
