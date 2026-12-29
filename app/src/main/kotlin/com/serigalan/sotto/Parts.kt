// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.app.ActivityManager
import com.serigalan.sotto.calls.RingRtc
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Backups
import com.serigalan.sotto.core.CallEngine
import com.serigalan.sotto.core.Calling
import com.serigalan.sotto.core.CloudBackups
import com.serigalan.sotto.core.Devices
import com.serigalan.sotto.core.Engine
import com.serigalan.sotto.core.Finding
import com.serigalan.sotto.core.FolderBackups
import com.serigalan.sotto.core.GroupEditing
import com.serigalan.sotto.core.Heard
import com.serigalan.sotto.core.HistoryStep
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.Line
import com.serigalan.sotto.core.Linking
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.ProfileEditing
import com.serigalan.sotto.core.SafetyNumbers
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.isLinked
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.device.CallAlerts
import com.serigalan.sotto.device.CallAudio
import com.serigalan.sotto.device.CallService
import com.serigalan.sotto.device.ChosenFolder
import com.serigalan.sotto.device.CodeScanner
import com.serigalan.sotto.device.ConnectionService
import com.serigalan.sotto.device.Happened
import com.serigalan.sotto.device.Look
import com.serigalan.sotto.device.Networks
import com.serigalan.sotto.device.Notifier
import com.serigalan.sotto.device.Outside
import com.serigalan.sotto.device.PictureShelf
import com.serigalan.sotto.device.PlaceFinder
import com.serigalan.sotto.device.Unheard
import com.serigalan.sotto.device.VoicePlayer
import com.serigalan.sotto.device.VoiceRecorder
import com.serigalan.sotto.signal.Signal
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.words.ChatLines
import com.serigalan.sotto.words.Words
import com.serigalan.sotto.words.chatLines
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The app put together, once the database is open. */
@OptIn(ExperimentalCoroutinesApi::class)
open class Parts(val app: App, val store: Store) {
    private val scope = app.scope
    val words = app.words

    /** What the user chose; there from the first moment on. */
    val choices: StateFlow<Choices> = store.live(Table.SETTING) { Choices.of(this) }.stateIn(scope, SharingStarted.Eagerly, Choices.of(store.db))
    val notifier = Notifier(app, store, words, scope, { choices.value.alert(it) }, { scope.launch { sweep() } }) { calling }

    /** The files of messages, encrypted one by one. */
    val media = MediaFiles(File(app.filesDir, "media"))
    val signal = Signal(store, media, app.clock, app.power, notifier, BuildConfig.VERSION_NAME, File(app.cacheDir, "signal"))
    private val online = signal.line.map { it == Line.ONLINE }.stateIn(scope, SharingStarted.Eagerly, false)
    val engine = Engine(store, media, signal.opener, signal.post, signal.uploads, app.clock, app.power, online, notifier) { if (it is Work.ReadLink) calling.links.read(it.key) else signal.work(it) }

    // What works only while there is a connection; tests have something else in its place.
    open val groups: GroupEditing get() = signal.groups
    open val finding: Finding get() = signal.finding
    open val profile: ProfileEditing get() = signal.profile
    open val safety: SafetyNumbers get() = signal.safety
    open val devices: Devices get() = signal.devices
    open val linking: Linking get() = signal.linking
    open val folderBackups: FolderBackups get() = signal.folderBackups
    open val cloudBackups: CloudBackups get() = signal.cloudBackups
    open fun look(): Flow<Look> = scanner.look()

    private val networks = Networks(app) { online ->
        app.journal.note(if (online) Happened.NETWORK else Happened.NO_NETWORK)
        if (online) signal.networkChanged()
    }
    val backups: Backups by lazy { Backups(store, app.clock, app.power, folderBackups, cloudBackups, online, networks.metered, { ChosenFolder.of(app, it) }) }
    val scanner = CodeScanner(app)

    val calling: Calling by lazy {
        Calling(store, signal.post, signal.calls, app.clock, engine.times, notifier, sound, engine.jobs::nudge, ::callEngine)
    }

    /** What carries the voices; a test has nothing to say. */
    protected open fun callEngine(report: (Heard) -> Unit): CallEngine =
        RingRtc(app, store.db[Account.ACI]!!, { store.db[Account.DEVICE]!!.toInt() }, report)

    val sound: CallAudio = CallAudio(app) { calling.hangUp() }
    val ringing = CallAlerts(app, this)
    val pictures = PictureShelf(store, media)
    val outside = Outside(app, media)
    val player = VoicePlayer(app, scope, { choices.value.speed }, { speed -> scope.launch { store.write { this[Choices.SPEED] = speed } } }, ::unheard)
    val recorder = VoiceRecorder(app)
    val places = PlaceFinder(app)
    val nav = Nav(this)

    private fun unheard(why: Unheard): Unit = when (why) {
        Unheard.NO_VOLUME -> nav.say(words.text(R.string.media_volume_zero), words.text(R.string.turn_up)) { player.turnUp() }
        Unheard.BROKEN -> nav.say(words.text(R.string.cannot_play))
    }

    private val days = flow {
        while (true) {
            emit(Unit)
            delay(words.times.untilMidnight())
        }
    }

    /** Goes off at once, and again when the words for times change: at midnight, or with the language of the phone. */
    private val spokenAnew = combine(app.language, days) { _, _ -> }

    /** What [block] makes of the database, again whenever it would come out differently. */
    fun <T> live(vararg tables: Table, block: SottoDb.(Words) -> T): Flow<T> = spokenAnew.flatMapLatest { store.live(*tables) { block(words) } }

    val chatLines: Flow<ChatLines> = live(Table.CHAT, Table.MESSAGE, Table.PERSON, Table.GRP, Table.ATTACHMENT, Table.SETTING) { chatLines(it) }
        // While a history is read the list changes all the time; it is enough to see it grow now and then.
        .conflate().onEach { if (signal.history.value is HistoryStep.Reading) delay(SELDOM) }

    /** Whether the connection has been away for a while. Short gaps are not told: every word redraws the display. */
    val away: Flow<Boolean> = signal.line.map { it == Line.CONNECTING || it == Line.WAITING }.distinctUntilChanged().transformLatest { away ->
        if (away) {
            emit(false)
            delay(PATIENCE)
        }
        emit(away)
    }

    /** Goes through with something even if the page that began it is left in the meantime. */
    suspend fun <T> through(what: suspend () -> T): T = scope.async { what() }.await()

    private var running: Job? = null

    private var linked = false
    private var lost = false

    /** Reads what has to be known before the first page can be made. */
    fun prepare() = store.db.run {
        linked = isLinked
        lost = this[Account.SIGNED_OUT] == true
    }

    /** Called once, after [prepare]: goes on with what was going on before the app was ended. */
    fun begin() {
        nav.begin(linked)
        networks.watch()
        scope.launch { noteLine() }
        scope.launch(Dispatchers.IO) {
            outside.forgetShared()
            sweep()
        }
        if (linked && !lost) start()
    }

    /** Connects and works, until the phone is no longer linked. */
    protected open fun start() {
        synchronized(this) {
            if (running?.isActive == true) return
            running = scope.launch {
                ConnectionService.start(app)
                val working = launch { engine.run() }
                launch(Dispatchers.Default.limitedParallelism(1)) { calling.run() }
                launch { ringing.watch() }
                launch { CallService.follow(app, this@Parts) }
                launch { keepUp() }
                launch { backups.run() }
                signal.run(engine.inbox::keep, engine.jobs::nudge)
                // The server does not want this device or this version any more.
                working.cancel()
                ConnectionService.stop(app)
            }
        }
    }

    /** The phone is a device of the account now, or another one than before: connects, and does what comes first. */
    fun startAnew() {
        start()
        engine.jobs.nudge()
    }

    /** Someone looks at the app. */
    fun resume() {
        if (running?.isActive != true) return
        // Android may have refused the service while the app was not in view.
        ConnectionService.start(app)
        signal.check()
    }

    /** Takes this phone off the account and forgets everything on it. */
    suspend fun unlink() {
        signal.unlink()
        app.getSystemService(ActivityManager::class.java).clearApplicationUserData()
    }

    /** What has to be looked after from time to time: our keys, contacts and groups, names. */
    private suspend fun keepUp() {
        while (true) {
            val now = app.clock.now()
            val due = store.read { (this[LOOKED_AFTER] ?: 0) + OFTEN - now }
            if (due <= 0) {
                store.write {
                    todo(Work.KeepKeys, now, once = true)
                    todo(Work.ReadStorage, now, once = true)
                    this[LOOKED_AFTER] = now
                }
                engine.jobs.nudge()
            }
            app.power.sleep(if (due > 0) due else OFTEN)
        }
    }

    /** Removes the files of messages that are gone. */
    suspend fun sweep() {
        val known = store.read { attachmentQueries.files().executeAsList().filterNotNullTo(HashSet()) }
        withContext(Dispatchers.IO) { media.sweep(known, app.clock.now()) }
    }

    private suspend fun noteLine() {
        var before = Line.OFF
        signal.line.drop(1).collect { line ->
            when (line) {
                Line.ONLINE -> app.journal.note(Happened.ONLINE)
                Line.SIGNED_OUT -> app.journal.note(Happened.SIGNED_OUT)
                Line.OUTDATED -> app.journal.note(Happened.OUTDATED)
                else -> if (before == Line.ONLINE) app.journal.note(Happened.LOST)
            }
            before = line
        }
    }

    private companion object {
        const val OFTEN = 6 * 3_600_000L
        const val PATIENCE = 4_000L
        const val SELDOM = 5_000L
        val LOOKED_AFTER = Key.number("app.looked.after")
    }
}
