// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

const val DATABASE = "sotto.db"

/** Opens the database, encrypted by SQLCipher with [key]. */
fun openStore(context: Context, key: ByteArray): Store {
    System.loadLibrary("sqlcipher")
    // Written like this SQLCipher takes the key as it is, instead of deriving one from a password for a long time.
    val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
    val driver = AndroidSqliteDriver(
        SottoDb.Schema, context, DATABASE, SupportOpenHelperFactory(raw.encodeToByteArray(), null, true),
        object : AndroidSqliteDriver.Callback(SottoDb.Schema) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                db.setForeignKeyConstraintsEnabled(true)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                // Signal forgets a message once it is told that it arrived, so by then it has to be on the disk.
                db.execSQL("PRAGMA synchronous = FULL")
            }
        },
    )
    val writer = Executors.newSingleThreadExecutor { Thread(it, "store") }.asCoroutineDispatcher()
    return Store(driver, writer, Dispatchers.IO.limitedParallelism(3))
}
