// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.app.Application
import android.content.res.Configuration
import android.util.Log
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.device.AndroidPower
import com.serigalan.sotto.device.Channels
import com.serigalan.sotto.device.DATABASE
import com.serigalan.sotto.device.DatabaseKey
import com.serigalan.sotto.device.Happened
import com.serigalan.sotto.device.Journal
import com.serigalan.sotto.device.openStore
import com.serigalan.sotto.store.Store
import com.serigalan.sotto.words.Words
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything that lives as long as the app does. It opens the database first; all else is in [Parts]. */
open class App : Application() {
    /** Whether the database is open yet. */
    sealed interface Opening {
        data object Under : Opening
        class Done(val parts: Parts) : Opening

        /** The key does not open the database any more. */
        data object Failed : Opening
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("Sotto", "failed in the background", e) })
    val clock = Clock { System.currentTimeMillis() }
    val journal by lazy { Journal(File(filesDir, "connection.log"), clock::now) }
    val words by lazy { Words(this, clock::now) }
    /** Whether a page of the app is on the display. */
    val inView = MutableStateFlow(false)
    val power by lazy { AndroidPower(this, inView) }
    private val opened = MutableStateFlow<Opening>(Opening.Under)
    val opening: StateFlow<Opening> = opened

    /** The language of the phone; what was put into words has to be said again when it changes. */
    private val spoken by lazy { MutableStateFlow(resources.configuration.locales[0]) }
    val language: StateFlow<Locale> get() = spoken

    override fun onCreate() {
        super.onCreate()
        Channels.create(this)
        journal.note(Happened.STARTED)
        scope.launch { open() }
    }

    /** The encrypted database; tests have one of their own. */
    protected open fun store(): Store = openStore(this, DatabaseKey(File(noBackupFilesDir, "database.key")).load())

    protected open fun parts(store: Store): Parts = Parts(this, store)

    private suspend fun open() {
        val parts = try {
            withContext(Dispatchers.IO) { parts(store()).also { it.prepare() } }
        } catch (e: Exception) {
            Log.e("Sotto", "cannot open the database", e)
            journal.note(Happened.FAILED)
            opened.value = Opening.Failed
            return
        }
        // The first page is made on the thread that draws it: Compose does not show what came to be behind its back.
        withContext(Dispatchers.Main) {
            parts.begin()
            opened.value = Opening.Done(parts)
        }
    }

    /** Starts over with nothing, for when the key of the database is lost. */
    fun startOver() {
        deleteDatabase(DATABASE)
        File(noBackupFilesDir, "database.key").delete()
        opened.value = Opening.Under
        scope.launch { open() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        spoken.value = newConfig.locales[0]
        Channels.create(this)
    }
}
