// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.store

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import app.cash.sqldelight.db.SqlDriver
import com.serigalan.sotto.model.Details
import java.io.Closeable
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/**
 * The database. All changes go through [write], one transaction at a time on one thread: what belongs together is
 * kept together or not at all, and the state of the encryption never runs in two directions.
 *
 * @param writer runs one thing at a time; [reader] may run several.
 */
class Store(
    private val driver: SqlDriver,
    private val writer: CoroutineContext,
    private val reader: CoroutineContext,
) : Closeable {
    val db: SottoDb = SottoDb(
        driver = driver,
        attachmentAdapter = Attachment.Adapter(EnumColumnAdapter(), EnumColumnAdapter()),
        deliveryAdapter = Delivery.Adapter(EnumColumnAdapter()),
        grpAdapter = Grp.Adapter(EnumColumnAdapter()),
        identityAdapter = Identity.Adapter(EnumColumnAdapter()),
        jobAdapter = Job.Adapter(EnumColumnAdapter()),
        memberAdapter = Member.Adapter(EnumColumnAdapter()),
        messageAdapter = Message.Adapter(EnumColumnAdapter(), EnumColumnAdapter(), DetailsAdapter),
        prekeyAdapter = Prekey.Adapter(EnumColumnAdapter(), EnumColumnAdapter()),
        sessionAdapter = Session.Adapter(EnumColumnAdapter()),
        used_keyAdapter = Used_key.Adapter(EnumColumnAdapter()),
    )

    /** Runs [block] as one transaction. It must not wait for anything but the database. */
    suspend fun <T> write(block: SottoDb.() -> T): T = withContext(writer) { db.transactionWithResult { db.block() } }

    suspend fun <T> read(block: SottoDb.() -> T): T = withContext(reader) { db.block() }

    /** The rows of a query, again whenever one of its tables changed and the rows are not the same. */
    fun <T : Any> rows(query: SottoDb.() -> Query<T>): Flow<List<T>> = db.query().asFlow().mapToList(reader).distinctUntilChanged()

    fun <T : Any> row(query: SottoDb.() -> Query<T>): Flow<T?> = db.query().asFlow().mapToOneOrNull(reader).distinctUntilChanged()

    /** What [block] reads, and again whenever one of [tables] changed and something else comes out. */
    fun <T> live(vararg tables: Table, block: SottoDb.() -> T): Flow<T> = channelFlow {
        val changed = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
        val names = tables.map { it.name.lowercase() }.toTypedArray()
        val listener = Query.Listener { changed.trySend(Unit) }
        driver.addListener(*names, listener = listener)
        try {
            for (change in changed) send(read(block))
        } finally {
            driver.removeListener(*names, listener = listener)
        }
    }.distinctUntilChanged()

    override fun close() = driver.close()
}

/** The tables whose changes something can wait for, by their names in the database. */
enum class Table { ATTACHMENT, CALL_LINK, CHAT, DELIVERY, GRP, MEMBER, MESSAGE, PERSON, REACTION, SETTING, VOTE }

private object DetailsAdapter : ColumnAdapter<Details, String> {
    override fun decode(databaseValue: String): Details = Details.of(databaseValue)
    override fun encode(value: Details): String = value.toJson()
}
