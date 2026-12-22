// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.KeyTurnTarget
import com.serigalan.kompakt.kit.detectPageSwipes
import kotlinx.coroutines.launch

/** What overlaps between one screen of a conversation and the next, so that the eye keeps its place. */
internal val OVERLAP = 48.dp

/**
 * Pages for what the kit's pages cannot hold, such as a conversation, which is laid out from its newest message and
 * loads as it goes back. [turn] moves the content by a screen, without animation: on e-ink a jump is one clean
 * redraw. The page keys and the kit's swipes turn it, the latter through the modifier this returns.
 */
@Composable
internal fun Modifier.turnedBy(turn: suspend (forward: Boolean) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val current = rememberUpdatedState(turn)
    val handler = remember { { forward: Boolean -> scope.launch { current.value(forward) }; Unit } }
    KeyTurnTarget(handler)
    return pointerInput(Unit) { detectPageSwipes(handler) }
}

/** Turns a conversation, laid out from the bottom: forward is down the screen, towards newer messages. */
@Composable
internal fun Modifier.chatPages(list: LazyListState): Modifier {
    val overlap = with(LocalDensity.current) { OVERLAP.toPx() }
    return turnedBy { forward ->
        val info = list.layoutInfo
        val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
        val step = (viewport - overlap).coerceAtLeast(viewport / 2)
        list.scrollBy(if (forward) -step else step)
    }
}
