// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.store

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is read again and again must not go through all messages there are, however short the code for it looks. */
class PlanTest {
    private val asked = ArrayList<String>()
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { SottoDb.Schema.create(it) }
    private val listening = object : app.cash.sqldelight.db.SqlDriver by driver {
        override fun <R> executeQuery(identifier: Int?, sql: String, mapper: (app.cash.sqldelight.db.SqlCursor) -> QueryResult<R>, parameters: Int, binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?): QueryResult<R> {
            asked += sql
            return driver.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }
    private val db = Store(listening, Dispatchers.Default, Dispatchers.Default).db

    private fun plan(query: Query<*>): List<String> {
        asked.clear()
        query.executeAsList()
        val steps = ArrayList<String>()
        driver.executeQuery(null, "EXPLAIN QUERY PLAN ${asked.single()}", { cursor ->
            while (cursor.next().value) steps += cursor.getString(3)!!
            QueryResult.Value(Unit)
        }, 0)
        return steps
    }

    private fun checkSeeks(name: String, query: Query<*>) {
        val steps = plan(query)
        val bad = steps.filter { it.startsWith("MATERIALIZE") || it.contains("AUTOMATIC") || Regex("SCAN (m|message|r|reaction|a|attachment)( |$)").containsMatchIn(it) }
        assertTrue("$name goes through too much: $steps", bad.isEmpty())
    }

    @Test fun nothingGoesThroughAllMessages() {
        // Numbers and texts do not matter for the plan, only what is asked.
        checkSeeks("overview", db.chatQueries.overview())
        checkSeeks("row", db.chatQueries.row(1))
        checkSeeks("newest", db.messageQueries.newest(1, 40))
        checkSeeks("named", db.messageQueries.named(1, 2))
        checkSeeks("namedIn", db.messageQueries.namedIn(1, 2, 3))
        checkSeeks("newerThan", db.messageQueries.newerThan(1, 2))
        checkSeeks("firstUnread", db.messageQueries.firstUnread(1))
        checkSeeks("unreadIn", db.messageQueries.unreadIn(1))
        checkSeeks("eventAt", db.messageQueries.eventAt(1, 2))
        checkSeeks("reactionsIn", db.messageQueries.reactionsIn(listOf(1, 2)))
        checkSeeks("allOf", db.messageQueries.allOf(listOf(1, 2)))
        checkSeeks("revisionsIn", db.messageQueries.revisionsIn(listOf(1, 2)))
        checkSeeks("deliveriesIn", db.messageQueries.deliveriesIn(listOf(1, 2)))
        checkSeeks("deliveries", db.messageQueries.deliveries(1))
        checkSeeks("pollBefore", db.messageQueries.pollBefore(1, "x", 2))
        checkSeeks("expired", db.messageQueries.expired(1))
        checkSeeks("nextExpiry", db.messageQueries.nextExpiry())
        checkSeeks("files", db.attachmentQueries.allIn(listOf(1, 2)))
        checkSeeks("find", db.messageQueries.find("\"abc\"", 10))
        assertTrue("uses its own index", plan(db.messageQueries.unreadIn(1)).first().contains("message_unread"))
    }
}
