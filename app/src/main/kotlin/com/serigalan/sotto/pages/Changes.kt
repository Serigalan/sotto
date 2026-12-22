// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.FindResult
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.GroupLinkResult
import com.serigalan.sotto.core.GroupResult
import com.serigalan.sotto.core.ProfileResult
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.SaveUi
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Why something did not work; null when it did. */
internal fun GroupResult.trouble(words: Words): String? = when (this) {
    GroupResult.DONE -> null
    GroupResult.OFFLINE -> words.text(R.string.offline)
    GroupResult.NOT_ALLOWED -> words.text(R.string.group_not_allowed)
    GroupResult.FAILED -> words.text(R.string.group_failed)
}

internal fun ProfileResult.trouble(words: Words): String? = when (this) {
    ProfileResult.DONE -> null
    ProfileResult.OFFLINE -> words.text(R.string.offline)
    ProfileResult.FAILED -> words.text(R.string.not_saved)
    ProfileResult.TAKEN -> words.text(R.string.username_taken)
    ProfileResult.WRONG -> words.text(R.string.username_wrong)
}

/** [wanted] is the number or the username as it was typed. */
internal fun FindResult.Not.trouble(words: Words, wanted: String, isNumber: Boolean): String = when (this) {
    FindResult.Not.NOBODY -> words.text(R.string.not_on_signal, wanted)
    FindResult.Not.WRONG -> words.text(if (isNumber) R.string.no_number else R.string.no_username)
    FindResult.Not.OFFLINE -> words.text(R.string.offline)
    FindResult.Not.TOO_OFTEN -> words.text(R.string.too_often)
}

internal fun GroupLinkResult.Not.trouble(words: Words): String = words.text(
    when (this) {
        GroupLinkResult.Not.NO_LINK -> R.string.join_no_link
        GroupLinkResult.Not.NOT_ACTIVE -> R.string.join_not_active
        GroupLinkResult.Not.BANNED -> R.string.join_banned
        GroupLinkResult.Not.OFFLINE -> R.string.offline
    },
)

/**
 * What a form saves on Signal's servers. It goes through even if the page is left meanwhile; until then nothing else can
 * be saved, and if it does not work the form says why.
 */
internal class Saving(private val parts: Parts, private val scope: CoroutineScope) {
    private val state = MutableStateFlow(SaveUi())
    val ui: StateFlow<SaveUi> = state

    /** Runs [what], which answers why it did not work, and [done] if it did. */
    fun start(what: suspend () -> String?, done: suspend () -> Unit) {
        if (state.value.busy) return
        state.value = SaveUi(busy = true)
        scope.launch {
            val trouble = parts.through(what)
            state.value = SaveUi(trouble = trouble)
            if (trouble == null) done()
        }
    }

    /** What is typed anew has nothing to do with the trouble any more. */
    fun forget() {
        if (!state.value.busy) state.value = SaveUi()
    }

    fun failed(trouble: String) {
        state.value = SaveUi(trouble = trouble)
    }
}

/**
 * Changes a group with one tap. While the server is asked, the page shows it as [pending]; if it does not work, the foot
 * says why. What is tapped in the meantime comes after it.
 */
internal class GroupChanges(private val parts: Parts, private val scope: CoroutineScope, private val group: String) {
    private val one = Mutex()
    val pending = MutableStateFlow<List<GroupEdit>>(emptyList())

    fun start(edit: GroupEdit, done: suspend () -> Unit = {}) {
        pending.update { it + edit }
        scope.launch {
            val trouble = one.withLock { parts.through { parts.groups.edit(group, edit) } }.trouble(parts.words)
            pending.update { it - edit }
            if (trouble == null) done() else parts.nav.say(trouble)
        }
    }
}

/** The last change of a kind that is under way, if there is one. */
internal inline fun <reified E : GroupEdit> List<GroupEdit>.last(): E? = filterIsInstance<E>().lastOrNull()
