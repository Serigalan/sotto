// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.GlyphButton
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PagedRows
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.Rule

/** What is being written, and what it is about. It outlives the screen, so that nothing typed is lost. */
@Stable
class ComposerState(text: String = "", named: List<NamedUi> = emptyList()) {
    var value by mutableStateOf(TextFieldValue(text, TextRange(text.length)))
        private set
    var named by mutableStateOf(named)
        private set

    /** What stands above the line: the message that is answered, or that one of ours is being changed. */
    var about by mutableStateOf<About?>(null)

    val text: String get() = value.text

    fun set(text: String, named: List<NamedUi> = emptyList()) {
        value = TextFieldValue(text, TextRange(text.length))
        this.named = named
    }

    /** The text and who is named in it, also by just writing the name out. */
    fun finished(people: List<PersonUi>): List<NamedUi> = withWrittenOut(text, named, people)

    internal fun typed(new: TextFieldValue) {
        named = moved(named, value.text, new.text, new.selection.end)
        value = new
    }

    internal val asked: Asked? get() = value.run { if (selection.collapsed) asked(text, selection.end, named) else null }

    /** Puts the name of [person] in the place of what was [asked]. */
    internal fun name(person: PersonUi, asked: Asked) {
        val old = value.text
        val cursor = value.selection.end
        val name = "@" + person.name
        val text = old.substring(0, asked.start) + name + " " + old.substring(cursor)
        val end = asked.start + name.length
        val kept = moved(named, old, text, end + 1)
        value = TextFieldValue(text, TextRange(end + 1))
        named = (kept + NamedUi(asked.start, end, person.id)).sortedBy { it.start }
    }

    sealed interface About {
        data class Answer(val message: Long, val quote: QuoteUi) : About
        data class Edit(val message: Long) : About
    }
}

/** The line a message is written in, with what it is about and who can be named above it. */
@Composable
internal fun Composer(state: ComposerState, ui: ChatUi, on: ChatActions) {
    val focus = remember { FocusRequester() }
    // Whoever chose to answer or to change a message goes on by typing.
    LaunchedEffect(state.about) { if (state.about != null) focus.requestFocus() }
    Column(Modifier.fillMaxWidth().background(Paper)) {
        val asked = if (ui.members.isEmpty()) null else state.asked
        val people = if (asked == null) emptyList() else matching(ui.members, asked.name)
        if (asked != null && people.isNotEmpty()) Suggestions(people) { state.name(it, asked) }
        Rule()
        state.about?.let { AboutLine(it) { on.notAbout() } }
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp), verticalAlignment = Alignment.Bottom) {
            val edits = state.about is ComposerState.About.Edit
            if (ui.canAttach && !edits) GlyphButton(Glyphs.AddCircle, stringResource(R.string.attach), on::attach, Modifier.padding(vertical = 6.dp), outlined = false)
            else Spacer(Modifier.width(10.dp))
            WritingField(state, ui, focus, on, Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 14.dp))
            val written = state.text.isNotBlank()
            val right = Modifier.padding(vertical = 6.dp)
            if (ui.canAttach && !edits && !written) GlyphButton(Glyphs.Mic, stringResource(R.string.record), on::record, right)
            else GlyphButton(if (edits) Glyphs.Check else Glyphs.Send, stringResource(if (edits) R.string.save else R.string.send), on::send, right, enabled = written)
        }
        Rule()
    }
}

/** In place of the line to write in while a voice note is recorded: how long it is, and what becomes of it. */
@Composable
internal fun RecordingFoot(foot: Foot.Recording, on: ChatActions) {
    Column(Modifier.fillMaxWidth().background(Paper)) {
        Rule()
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextMMD(stringResource(R.string.recording, foot.length), Modifier.weight(1f), style = KitType.Body)
            GlyphButton(Glyphs.Close, stringResource(R.string.discard), on::discard)
            GlyphButton(Glyphs.Send, stringResource(R.string.send), on::send)
        }
        Rule()
    }
}

/** Grows up to five lines. Its cursor stands still: on e-ink a blinking one would redraw the screen all the time. */
@Composable
private fun WritingField(state: ComposerState, ui: ChatUi, focus: FocusRequester, on: ChatActions, modifier: Modifier) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val style = KitType.Body
    val label = stringResource(R.string.write_here)
    val named = state.named
    BasicTextField(
        value = state.value,
        onValueChange = state::typed,
        modifier = modifier.fillMaxWidth().heightIn(max = 130.dp).focusRequester(focus).semantics { contentDescription = label },
        textStyle = style,
        cursorBrush = SolidColor(Color.Unspecified),
        onTextLayout = { layout = it },
        visualTransformation = { text ->
            TransformedText(
                buildAnnotatedString {
                    append(text.text)
                    for (name in named) if (name.end <= text.length) addStyle(SpanStyle(fontWeight = FontWeight.Bold), name.start, name.end)
                },
                OffsetMapping.Identity,
            )
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = if (ui.enterSends) ImeAction.Send else ImeAction.Default,
        ),
        keyboardActions = KeyboardActions(onSend = { on.send() }),
        maxLines = 5,
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().drawWithContent {
                    drawContent()
                    val selection = state.value.selection
                    val at = layout?.takeIf { selection.collapsed && selection.end <= it.layoutInput.text.length }?.getCursorRect(selection.end) ?: return@drawWithContent
                    val x = at.left + 1.5.dp.toPx()
                    drawLine(Ink, Offset(x, at.top), Offset(x, at.bottom), 2.dp.toPx())
                },
            ) { field() }
        },
    )
}

@Composable
private fun AboutLine(about: ComposerState.About, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val text = when (about) {
            is ComposerState.About.Answer -> stringResource(R.string.quote_of, about.quote.author, about.quote.text)
            is ComposerState.About.Edit -> stringResource(R.string.edit_message)
        }
        SetOff(Modifier.weight(1f)) { TextMMD(text, style = KitType.BodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        GlyphButton(Glyphs.Close, stringResource(R.string.cancel), onClose, outlined = false)
    }
}

/** Who can be named; at most four at a time, so that the line below stays in view above the keyboard. */
@Composable
private fun Suggestions(people: List<PersonUi>, onPick: (PersonUi) -> Unit) {
    val shown = people.size.coerceAtMost(MOST_SUGGESTED)
    Column {
        Rule()
        Box(Modifier.height(56.dp * shown)) {
            PagedRows(people.size, rows = shown, key = { people[it].id }) { i ->
                ActionRow(stringResource(R.string.mention_of, people[i].name), { onPick(people[i]) })
            }
        }
    }
}

private const val MOST_SUGGESTED = 4
