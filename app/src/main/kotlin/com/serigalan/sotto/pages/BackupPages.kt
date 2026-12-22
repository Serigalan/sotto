// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.BackupEvery
import com.serigalan.sotto.core.BackupPlace
import com.serigalan.sotto.core.BackupPlan
import com.serigalan.sotto.core.BackupTrouble
import com.serigalan.sotto.core.FoundBackup
import com.serigalan.sotto.core.RestoreResult
import com.serigalan.sotto.core.RestoreStep
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.isMain
import com.serigalan.sotto.device.ChosenFolder
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.BackupActions
import com.serigalan.sotto.ui.BackupScreen
import com.serigalan.sotto.ui.BackupUi
import com.serigalan.sotto.ui.BackupsScreen
import com.serigalan.sotto.ui.ChoiceScreen
import com.serigalan.sotto.ui.EnterKeyScreen
import com.serigalan.sotto.ui.FoundBackupsScreen
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.RecoveryKeyScreen
import com.serigalan.sotto.ui.RestoreScreen
import com.serigalan.sotto.ui.SaveUi
import com.serigalan.sotto.ui.StepScreen
import com.serigalan.sotto.words.Words
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun BackupEvery.words(words: Words) = words.text(
    when (this) {
        BackupEvery.DAY -> R.string.backup_daily
        BackupEvery.WEEK -> R.string.backup_weekly
        BackupEvery.BY_HAND -> R.string.backup_by_hand
    },
)

private fun BackupTrouble.words(words: Words) = words.text(
    when (this) {
        BackupTrouble.NO_FOLDER -> R.string.backup_no_folder
        BackupTrouble.NO_KEY -> R.string.backup_no_key
        BackupTrouble.OFFLINE -> R.string.backup_offline
        BackupTrouble.TOO_OFTEN -> R.string.backup_too_often
        BackupTrouble.TOO_LARGE -> R.string.backup_too_large
        BackupTrouble.FAILED -> R.string.backup_failed
    },
)

/** "Wöchentlich, ab 27. Dez., 02:00" */
private fun BackupPlan.rhythm(words: Words, now: Long): String {
    val at = next ?: return every.words(words)
    return if (at <= now) words.text(R.string.backup_soon, every.words(words)) else words.text(R.string.backup_from, every.words(words), words.times.full(at))
}

private fun BackupPlan.last(words: Words): String = when {
    trouble != null -> trouble!!.words(words)
    lastAt == 0L -> words.text(R.string.backup_none_yet)
    else -> words.text(R.string.backup_size, words.times.full(lastAt), words.size(size))
}

class BackupsPage(parts: Parts) : Page(parts) {
    private class Now(val local: String, val cloud: String, val main: Boolean)

    private val now = combine(parts.backups.plan(BackupPlace.FOLDER), parts.backups.plan(BackupPlace.CLOUD), parts.live(Table.SETTING) { isMain }, parts.backups.writing) { local, cloud, main, writing ->
        fun line(place: BackupPlace, plan: BackupPlan) = when {
            !plan.on -> parts.words.text(R.string.off)
            writing == place -> parts.words.text(R.string.writing_backup)
            plan.trouble != null -> plan.last(parts.words)
            else -> plan.rhythm(parts.words, parts.app.clock.now())
        }
        Now(line(BackupPlace.FOLDER, local), line(BackupPlace.CLOUD, cloud), main)
    }.held()

    override suspend fun ready() {
        now.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val shown by now.collectAsStateWithLifecycle()
        val now = shown ?: return
        BackupsScreen(
            now.local, now.cloud, now.main, { nav.back() }, onLocal = { nav.open(BackupPage(parts, BackupPlace.FOLDER)) }, onCloud = { nav.open(BackupPage(parts, BackupPlace.CLOUD)) },
            onRestore = { nav.open(RestorePage(parts)) }, onKey = { nav.open(RecoveryKeyPage(parts)) },
        )
    }
}

/** Opens Android's picker for folders. */
@Composable
private fun folderPicker(parts: Parts, onFolder: (Uri) -> Unit): () -> Unit {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) onFolder(it) }
    return {
        try {
            pick.launch(null)
        } catch (_: ActivityNotFoundException) {
            parts.nav.say(parts.words.text(R.string.no_folder_picker))
        }
    }
}

/** One of the two kinds of backups. */
class BackupPage(parts: Parts, private val place: BackupPlace) : Page(parts) {
    private val title = parts.words.text(if (place == BackupPlace.FOLDER) R.string.local_backups else R.string.cloud_backups)
    private val plan = parts.backups.plan(place).held()
    private val ui = combine(plan.filterNotNull(), parts.backups.writing) { plan, writing ->
        BackupUi(
            plan.on, plan.rhythm(parts.words, parts.app.clock.now()), plan.last(parts.words), writing == place,
            folder = plan.folder?.takeIf { place == BackupPlace.FOLDER }?.let(ChosenFolder::nameOf), kept = plan.keep.takeIf { place == BackupPlace.FOLDER },
        )
    }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    private fun later(what: suspend () -> Unit) {
        parts.app.scope.launch { what() }
    }

    /** The page says how it went. */
    private fun write() = later { parts.backups.write(place) }

    private fun delete() = later {
        val trouble = parts.backups.deleteCloud()
        nav.say(trouble?.words(parts.words) ?: parts.words.text(R.string.cloud_deleted))
    }

    private fun chosen(uri: Uri) = later {
        if (ChosenFolder.keep(parts.app, uri, plan.value?.folder)) parts.backups.setFolder(uri.toString())
        else nav.say(parts.words.text(R.string.backup_no_folder))
    }

    @Composable
    override fun Show() {
        val shown by ui.collectAsStateWithLifecycle()
        val now = shown ?: return
        val ask = rememberAsk()
        val pick = folderPicker(parts, ::chosen)
        val words = parts.words
        BackupScreen(title, now, object : BackupActions() {
            override fun back() {
                nav.back()
            }

            override fun turn(on: Boolean) = when {
                now.writing -> Unit
                place == BackupPlace.FOLDER -> if (on && now.folder == null) pick() else later { parts.backups.setOn(place, on) }
                on -> ask(words.text(R.string.ask_cloud_on), words.text(R.string.turn_on), words.text(R.string.ask_cloud_on_text)) { later { parts.backups.setOn(place, true) } }
                else -> ask(words.text(R.string.ask_cloud_off), words.text(R.string.delete), words.text(R.string.ask_cloud_off_text)) { delete() }
            }

            override fun every() = nav.open(BackupEveryPage(parts, place, title))
            override fun folder() = pick()
            override fun keep() = nav.open(BackupKeepPage(parts, title))
            override fun write() = this@BackupPage.write()
        })
    }
}

class BackupEveryPage(parts: Parts, private val place: BackupPlace, private val kind: String) : Page(parts) {
    private val plan = parts.backups.plan(place).held()

    override suspend fun ready() {
        plan.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by plan.collectAsStateWithLifecycle()
        val chosen = (now ?: return).every
        ChoiceScreen(parts.words.text(R.string.backup_frequency), kind, BackupEvery.entries.map { it.words(parts.words) }, chosen.ordinal, { nav.back() }) { i ->
            parts.app.scope.launch { parts.backups.setEvery(place, BackupEvery.entries[i]) }
        }
    }
}

class BackupKeepPage(parts: Parts, private val kind: String) : Page(parts) {
    private val plan = parts.backups.plan(BackupPlace.FOLDER).held()

    override suspend fun ready() {
        plan.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by plan.collectAsStateWithLifecycle()
        val chosen = (now ?: return).keep
        ChoiceScreen(parts.words.text(R.string.backup_keep), kind, KEEP.map { parts.words.count(R.plurals.backups_kept, it) }, KEEP.indexOf(chosen), { nav.back() }) { i ->
            parts.app.scope.launch { parts.backups.setKeep(KEEP[i]) }
        }
    }

    private companion object {
        val KEEP = listOf(1, 2, 3, 5, 10)
    }
}

class RecoveryKeyPage(parts: Parts) : Page(parts) {
    private class Known(val key: String?)

    private val key = parts.live(Table.SETTING) { Known(this[Account.POOL]) }.held()

    override suspend fun ready() {
        key.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by key.collectAsStateWithLifecycle()
        RecoveryKeyScreen((now ?: return).key) { nav.back() }
    }
}

/** Asks where a backup is to come from. */
class RestorePage(parts: Parts) : Page(parts) {
    private fun found(uri: Uri) = scope.launch {
        val backups = withContext(Dispatchers.IO) { ChosenFolder.of(parts.app, uri.toString()) }?.let { parts.folderBackups.find(it) }.orEmpty()
        nav.open(if (backups.size == 1) RestoringPage(parts, backups.single()) else FoundBackupsPage(parts, backups))
    }

    @Composable
    override fun Show() = RestoreScreen({ nav.back() }, folderPicker(parts) { found(it) }) { nav.open(RestoringPage(parts, null)) }
}

/** The backups in a folder, if there are any. */
class FoundBackupsPage(parts: Parts, private val backups: List<FoundBackup>) : Page(parts) {
    @Composable
    override fun Show() =
        if (backups.isEmpty()) StepScreen(parts.words.text(R.string.restore_backup), parts.words.text(R.string.no_backup_there), onBack = { nav.back() })
        else FoundBackupsScreen(backups.map { parts.words.times.full(it.at) }, { nav.back() }) { nav.open(RestoringPage(parts, backups[it])) }
}

/** Reads a backup back in: one from a folder, or without that the one with Signal. */
class RestoringPage(parts: Parts, private val backup: FoundBackup?) : Page(parts) {
    private sealed interface State {
        data class Working(val text: String) : State
        data class NeedsKey(val save: SaveUi) : State
        data class Over(val text: String, val done: Boolean) : State
    }

    private val state = MutableStateFlow<State>(State.Working(parts.words.text(R.string.working)))
    override val holds: Boolean get() = state.value.let { it is State.Working || (it is State.NeedsKey && it.save.busy) }

    init {
        // The key of the account usually fits, and then nobody has to type it.
        read(null)
    }

    private var toldAt = 0L

    /** How far it is, but not so often that the display is redrawn all the time. */
    private fun tell(step: RestoreStep) {
        val now = parts.app.clock.now()
        if (now - toldAt < SELDOM) return
        toldAt = now
        val words = parts.words
        state.value = State.Working(
            when (step) {
                is RestoreStep.Loading -> words.text(R.string.restore_loading, step.percent)
                is RestoreStep.Messages -> words.text(R.string.restore_messages, count(step.count))
                is RestoreStep.Files -> words.text(R.string.restore_files, step.done, step.all)
            },
        )
    }

    private fun count(number: Int): String = NumberFormat.getIntegerInstance(parts.app.language.value).format(number)

    private fun read(key: String?) = scope.launch {
        if (key != null) state.value = State.NeedsKey(SaveUi(busy = true))
        val result = parts.through { if (backup != null) parts.folderBackups.read(backup, key, ::tell) else parts.cloudBackups.read(::tell) }
        val words = parts.words
        state.value = when (result) {
            is RestoreResult.Done -> State.Over(words.text(R.string.restore_done, count(result.messages), count(result.files)), true)
            RestoreResult.Not.NO_KEY -> if (backup != null) State.NeedsKey(SaveUi()) else State.Over(words.text(R.string.no_recovery_key), false)
            RestoreResult.Not.WRONG_KEY -> if (backup != null) State.NeedsKey(SaveUi(trouble = if (key != null) words.text(R.string.restore_wrong_key) else null)) else State.Over(words.text(R.string.restore_wrong_key), false)
            RestoreResult.Not.OTHER_ACCOUNT -> State.Over(words.text(R.string.restore_other_account), false)
            RestoreResult.Not.DAMAGED -> State.Over(words.text(R.string.restore_damaged), false)
            RestoreResult.Not.TOO_NEW -> State.Over(words.text(R.string.restore_too_new), false)
            RestoreResult.Not.OFFLINE -> State.Over(words.text(R.string.offline), false)
            RestoreResult.Not.NONE_THERE -> State.Over(words.text(R.string.no_backup_in_cloud), false)
            RestoreResult.Not.FAILED -> State.Over(words.text(R.string.restore_failed), false)
        }
    }

    @Composable
    override fun Show() {
        val now by state.collectAsStateWithLifecycle()
        val title = parts.words.text(R.string.restore_backup)
        when (val it = now) {
            is State.Working -> StepScreen(title, it.text)
            is State.NeedsKey -> EnterKeyScreen(parts.words.times.full(backup!!.at), it.save, { nav.back() }) { key -> read(key) }
            is State.Over -> if (it.done) StepScreen(title, it.text, parts.words.text(R.string.done)) { nav.toFirst() } else StepScreen(title, it.text, onBack = { nav.back() })
        }
    }

    private companion object {
        const val SELDOM = 3_000L
    }
}
