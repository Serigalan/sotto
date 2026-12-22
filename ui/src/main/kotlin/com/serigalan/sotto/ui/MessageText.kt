// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.Ink

/**
 * The text of a message with its styles, and its links underlined as on paper. Each spoiler takes a line of its
 * own: a button as wide as the message that unfolds what it hides below it, and folds it away again. The button
 * stays where it is, so a second tap lands on it too.
 *
 * @param key tells the message, so that what was unfolded stays so while it is on the screen.
 */
@Composable
internal fun MessageText(message: TextUi, style: TextStyle, key: Any, onLink: (String) -> Unit) {
    val text = remember(message) { styled(message, onLink) }
    val spoilers = remember(message) { spoilersOf(message) }
    if (spoilers.isEmpty()) {
        TextMMD(text, style = style)
        return
    }
    var open by remember(key) { mutableStateOf(emptySet<Int>()) }
    // As wide as the widest line of text, so that a button fills the message without widening it.
    Column(Modifier.width(IntrinsicSize.Max)) {
        var at = 0
        spoilers.forEachIndexed { i, hidden ->
            text.trimmed(at, hidden.first)?.let { TextMMD(it, style = style) }
            val shown = i in open
            InlineButton(
                stringResource(if (shown) R.string.collapse else R.string.expand),
                { open = if (shown) open - i else open + i },
                Modifier.padding(vertical = 6.dp).fillMaxWidth(),
            )
            if (shown) text.trimmed(hidden.first, hidden.last + 1)?.let { SetOff { TextMMD(it, style = style) } }
            at = hidden.last + 1
        }
        text.trimmed(at, text.length)?.let { TextMMD(it, style = style) }
    }
}

/** With a line at its side, as a quote is, so that it reads apart from the rest. */
@Composable
internal fun SetOff(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(modifier.height(IntrinsicSize.Min)) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(Ink))
        Box(Modifier.padding(start = 8.dp)) { content() }
    }
}

private fun styled(message: TextUi, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    val text = message.text
    append(text)
    for (span in message.spans) {
        val style = when (span.mark) {
            Mark.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            Mark.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            Mark.STRIKETHROUGH -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            Mark.MONOSPACE -> SpanStyle(fontFamily = FontFamily.Monospace)
            Mark.SPOILER -> continue
        }
        addStyle(style, span.start.coerceIn(0, text.length), span.end.coerceIn(0, text.length))
    }
    val underlined = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
    for (link in findLinks(text)) addLink(LinkAnnotation.Clickable(link.url, underlined) { onLink(link.url) }, link.start, link.end)
}

/** The part from [start] to [end] without the spaces and line breaks around it; null if nothing is left. */
private fun AnnotatedString.trimmed(start: Int, end: Int): AnnotatedString? {
    var from = start
    var to = end
    while (from < to && text[from].isWhitespace()) from++
    while (to > from && text[to - 1].isWhitespace()) to--
    return if (from < to) subSequence(from, to) else null
}

/**
 * The parts marked as spoilers in order, overlapping ones joined. Punctuation right after one goes with it, so that
 * no line holds a lone full stop.
 */
internal fun spoilersOf(message: TextUi): List<IntRange> {
    val text = message.text
    val joined = ArrayList<IntRange>()
    val marked = message.spans.filter { it.mark == Mark.SPOILER }
        .map { it.start.coerceIn(0, text.length) until it.end.coerceIn(0, text.length) }
        .filter { !it.isEmpty() }.sortedBy { it.first }
    for (range in marked) {
        val last = joined.lastOrNull()
        if (last != null && range.first <= last.last + 1) joined[joined.lastIndex] = last.first..maxOf(last.last, range.last) else joined += range
    }
    return joined.mapIndexed { i, range ->
        val limit = joined.getOrNull(i + 1)?.first ?: text.length
        var end = range.last + 1
        while (end < limit && !text[end].isWhitespace() && !text[end].isLetterOrDigit()) end++
        range.first until end
    }
}
