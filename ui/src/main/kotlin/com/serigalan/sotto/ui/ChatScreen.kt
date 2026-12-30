// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.HoldMessages
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.Rule
import com.serigalan.kompakt.kit.SecondaryButton

open class ChatActions {
    open fun back() = Unit
    open fun details() = Unit
    open fun call() = Unit

    /** What can be done with a message. */
    open fun message(message: Long) = Unit

    /** Goes to what a message answers. */
    open fun quoted(message: Long) = Unit
    open fun reactions(message: Long) = Unit
    open fun again(message: Long) = Unit
    open fun link(url: String) = Unit

    /** Loads a file that is not here yet. */
    open fun load(file: Long) = Unit
    open fun photo(file: Long) = Unit
    open fun file(file: Long) = Unit

    /** Shows a photo that can be seen once. */
    open fun once(message: Long) = Unit

    /** Plays a voice note, or stops it. */
    open fun play(file: Long) = Unit

    /** The next speed for the voice note that plays. */
    open fun speed() = Unit
    open fun vote(message: Long, option: Int) = Unit

    /** Who voted for what. */
    open fun votes(message: Long) = Unit

    /** Writes to whom a contact card is of, or puts the card into the phone book. */
    open fun write(message: Long, card: Int) = Unit
    open fun keep(message: Long, card: Int) = Unit
    open fun place(place: Place) = Unit

    /** Begins a voice note, throws it away, or sends it. */
    open fun record() = Unit
    open fun discard() = Unit

    /** The oldest message there is comes into view, so more are needed. */
    open fun older() = Unit
    open fun attach() = Unit
    open fun send() = Unit

    /** Not an answer after all, or not to be changed. */
    open fun notAbout() = Unit
    open fun answer(id: String) = Unit
}

/** Where a conversation is being read. It outlives the screen, so that coming back leads to the same place. */
@Stable
class ChatPlace {
    internal val list = LazyListState()

    /** Watched by the screen: going to a message that is loaded already changes nothing else. */
    internal var wanted by mutableStateOf<Any?>(null)
        private set
    private var newest: Any? = null

    /** Brings the entry with this key to the top of the screen, once it is there. */
    fun show(key: Any) {
        wanted = key
    }

    /** Keeps the newest message in view if it was, or if what came is ours; everything else stays where it is. */
    internal fun follow(entries: List<Entry>, height: Int, line: Int) {
        val first = entries.firstOrNull() ?: return
        val target = wanted?.let { key -> entries.indexOfFirst { it.key == key } } ?: -1
        when {
            target >= 0 -> {
                wanted = null
                // Counted from the foot of the screen; what is newer fills the room below as far as there is any.
                // The line above what is new goes to the very top, a message to where it is seen from its beginning.
                list.requestScrollToItem(target, -(if (entries[target] == Entry.Unread) height - line else height / 2).coerceAtLeast(0))
            }
            newest != null && first.key != newest -> {
                val atEnd = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
                if (atEnd || (first as? Entry.Message)?.message?.mine == true) list.requestScrollToItem(0)
            }
        }
        newest = first.key
    }
}

@Composable
fun ChatScreen(ui: ChatUi, place: ChatPlace, composer: ComposerState, on: ChatActions) {
    val actions = buildList {
        if (ui.canCall) add(HeaderAction(Glyphs.Phone, stringResource(R.string.call), onClick = on::call))
        add(HeaderAction(Glyphs.More, stringResource(R.string.details), onClick = on::details))
    }
    Screen(ui.title, on::back, ui.subtitle, actions, on::details, foot = {
        when (val foot = ui.foot) {
            Foot.Write -> Composer(composer, ui, on)
            is Foot.Recording -> RecordingFoot(foot, on)
            is Foot.Closed -> ClosedFoot(foot)
            is Foot.Question -> QuestionFoot(foot, on::answer)
        }
    }) {
        Column {
            ui.running?.let { RunningStrip(it, on::call) }
            Box(Modifier.weight(1f)) { Messages(ui, place, on) }
        }
    }
}

/** The conversation, laid out from its newest message at the foot. */
@Composable
private fun Messages(ui: ChatUi, place: ChatPlace, on: ChatActions) {
    val list = place.list
    val older by rememberUpdatedState(if (ui.more) on::older else null)
    BoxWithConstraints(Modifier.fillMaxSize().chatPages(list)) {
        val height = constraints.maxHeight
        val line = with(LocalDensity.current) { 44.dp.roundToPx() }
        // Read here, so that a new place to go to is followed even if the entries stay the same.
        place.wanted
        SideEffect { place.follow(ui.entries, height, line) }
        LazyColumn(
            Modifier.fillMaxSize(), list, reverseLayout = true, userScrollEnabled = false,
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            items(ui.entries, { it.key }, { it::class }) { entry ->
                when (entry) {
                    is Entry.Day -> Between(entry.text, bold = true)
                    Entry.Unread -> NewLine()
                    is Entry.News -> Between(stringResource(R.string.news_at, entry.text, entry.time), bold = false)
                    is Entry.Message -> Bubble(entry.message, ui.large, ui.playing, on)
                }
            }
        }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.run { (visibleItemsInfo.lastOrNull()?.index ?: 0) >= totalItemsCount - AHEAD } }
            .collect { near -> if (near) older?.invoke() }
    }
    // What is new may still not reach beyond the screen.
    LaunchedEffect(ui.entries.size) {
        if (list.layoutInfo.run { (visibleItemsInfo.lastOrNull()?.index ?: 0) >= totalItemsCount - AHEAD }) older?.invoke()
    }
}

@Composable
private fun ClosedFoot(foot: Foot.Closed) {
    Column(Modifier.fillMaxWidth().background(Paper)) {
        Rule()
        TextMMD(foot.why, Modifier.padding(horizontal = 16.dp, vertical = 18.dp), style = KitType.BodySmall)
        Rule()
    }
}

/** A question in place of the line to write in: what can be chosen side by side, and below it what goes on with it. */
@Composable
private fun QuestionFoot(foot: Foot.Question, onAnswer: (String) -> Unit) {
    HoldMessages()
    Column(Modifier.fillMaxWidth().background(Paper)) {
        Rule()
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            TextMMD(foot.title, style = KitType.Name)
            foot.text?.let { TextMMD(it, Modifier.padding(top = 6.dp), style = KitType.BodySmall) }
            val others = foot.answers.dropLast(1)
            val yes = foot.answers.last()
            if (others.size > 1) {
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (answer in others) SecondaryButton(answer.text, { onAnswer(answer.id) }, Modifier.weight(1f), ButtonSize.MEDIUM)
                }
                PrimaryButton(yes.text, { onAnswer(yes.id) }, Modifier.padding(top = 8.dp).fillMaxWidth(), ButtonSize.MEDIUM)
            } else {
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (answer in others) SecondaryButton(answer.text, { onAnswer(answer.id) }, Modifier.weight(1f), ButtonSize.MEDIUM)
                    PrimaryButton(yes.text, { onAnswer(yes.id) }, Modifier.weight(1f), ButtonSize.MEDIUM)
                }
            }
        }
        Rule()
    }
}

/** How many entries before the last one that is loaded more are asked for. */
private const val AHEAD = 15
