// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.AddStep
import com.serigalan.sotto.core.MainResult
import com.serigalan.sotto.core.OtherDevice
import com.serigalan.sotto.ui.BecomeMainScreen
import com.serigalan.sotto.ui.DevicesScreen
import com.serigalan.sotto.ui.FactUi
import com.serigalan.sotto.ui.LinkDeviceScreen
import com.serigalan.sotto.ui.LinkingDeviceScreen
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** Makes this phone the main device of the account. */
class BecomeMainPage(parts: Parts) : Page(parts) {
    private val saving = Saving(parts, scope)
    private val needsCode = MutableStateFlow(false)
    override val holds: Boolean get() = saving.ui.value.busy

    private fun become(code: String) = saving.start({
        val result = parts.devices.becomeMain(code.toIntOrNull())
        if (result == MainResult.NEEDS_CODE) needsCode.value = true
        when (result) {
            MainResult.DONE -> null
            MainResult.OFFLINE -> parts.words.text(R.string.offline)
            MainResult.NO_KEY -> parts.words.text(R.string.no_recovery_key)
            MainResult.REFUSED -> parts.words.text(R.string.main_refused)
            MainResult.NEEDS_CODE -> parts.words.text(R.string.main_needs_code)
            MainResult.WRONG_CODE -> parts.words.text(R.string.main_wrong_code)
            MainResult.LOCKED -> parts.words.text(R.string.main_locked)
            MainResult.TOO_OFTEN -> parts.words.text(R.string.too_often)
            MainResult.FAILED -> parts.words.text(R.string.main_failed)
        }
    }) {
        nav.say(parts.words.text(R.string.is_main_now))
        nav.back()
    }

    @Composable
    override fun Show() {
        val save by saving.ui.collectAsStateWithLifecycle()
        val code by needsCode.collectAsStateWithLifecycle()
        BecomeMainScreen(save, code, { nav.back() }, ::become)
    }
}

/** The other devices of the account. */
class DevicesPage(parts: Parts) : Page(parts) {
    private class Known(val devices: List<OtherDevice>?)

    private val known = MutableStateFlow<Known?>(null)

    init {
        renew()
    }

    private fun renew() = scope.launch {
        val now = parts.through { parts.devices.others() }
        // Without a connection the list from before is better than none.
        known.value = Known(now ?: known.value?.devices)
    }

    override suspend fun ready() {
        known.first { it != null }
    }

    private fun name(device: OtherDevice) = device.name ?: parts.words.text(R.string.unnamed_device)

    private fun remove(device: OtherDevice) = scope.launch {
        if (!parts.through { parts.devices.remove(device.number) }) nav.say(parts.words.text(R.string.not_unlinked))
        renew()
    }

    private fun add() = nav.open(
        ScanPage(parts, parts.words.text(R.string.link_device), paste = true) { code ->
            if (!code.startsWith("sgnl://linkdevice?")) parts.words.text(R.string.add_no_code)
            else {
                nav.open(LinkDevicePage(parts, code) { renew() }, replace = true)
                null
            }
        },
    )

    @Composable
    override fun Show() {
        val now by known.collectAsStateWithLifecycle()
        val ask = rememberAsk()
        val words = parts.words
        val devices = now?.devices
        DevicesScreen(devices?.map { FactUi(name(it), words.text(R.string.last_active, words.times.day(words.times.date(it.seenAt)))) }, if (now != null) words.text(R.string.offline) else null, { nav.back() }, ::add) { i ->
            val device = devices!![i]
            ask(words.text(R.string.ask_unlink_device, name(device)), words.text(R.string.unlink_device)) { remove(device) }
        }
    }
}

/** Why a device could not be let in, or not as it should be. */
private fun AddStep.Failed.words(words: Words): String = words.text(
    when (this) {
        AddStep.Failed.OFFLINE -> R.string.offline
        AddStep.Failed.NO_CODE -> R.string.add_no_code
        AddStep.Failed.EXPIRED -> R.string.add_expired
        AddStep.Failed.TOO_MANY_DEVICES -> R.string.add_too_many
        AddStep.Failed.OUTDATED -> R.string.add_outdated
        AddStep.Failed.WITHOUT_HISTORY -> R.string.add_without_history
        AddStep.Failed.OTHER -> R.string.add_other
    },
)

/** Lets the device in whose code was found. */
class LinkDevicePage(parts: Parts, private val url: String, private val done: () -> Unit) : Page(parts) {
    /** How far it is; null as long as nothing goes on. */
    private val step = MutableStateFlow<AddStep?>(null)
    private val trouble = MutableStateFlow<String?>(null)
    private var linking: Job? = null
    override val holds: Boolean get() = step.value != null

    private fun link(history: Boolean) {
        if (step.value != null) return
        step.value = AddStep.Linking
        linking = scope.launch {
            parts.devices.add(url, history).flowOn(Dispatchers.Default).collect { now ->
                when (now) {
                    AddStep.Linking, is AddStep.Copying -> step.value = now
                    AddStep.Done -> leave(parts.words.text(R.string.device_linked))
                    AddStep.Failed.WITHOUT_HISTORY -> leave(AddStep.Failed.WITHOUT_HISTORY.words(parts.words))
                    is AddStep.Failed -> {
                        step.value = null
                        trouble.value = now.words(parts.words)
                    }
                }
            }
        }
    }

    /** By now the device is linked. It only has to do without the history. */
    private fun cancel() {
        linking?.cancel()
        leave(AddStep.Failed.WITHOUT_HISTORY.words(parts.words))
    }

    private fun leave(word: String) {
        step.value = null
        nav.say(word)
        done()
        nav.back()
    }

    @Composable
    override fun Show() {
        val now by step.collectAsStateWithLifecycle()
        val why by trouble.collectAsStateWithLifecycle()
        when (val it = now) {
            null -> LinkDeviceScreen(why, { nav.back() }, ::link)
            is AddStep.Copying -> LinkingDeviceScreen(
                parts.words.text(R.string.copying_history), if (it.files > 0) parts.words.text(R.string.restore_files, it.done, it.files) else null, ::cancel,
            )
            else -> LinkingDeviceScreen(parts.words.text(R.string.linking_device), null, null)
        }
    }
}
