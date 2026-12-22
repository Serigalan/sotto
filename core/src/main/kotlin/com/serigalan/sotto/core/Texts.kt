// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.MENTION_MARK
import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.model.TextSpan

/** A text as people read it: every mention is written out as a name, and the styles moved along. */
class Spelled(val text: String, val styles: List<TextSpan>, /** Where the names stand. */ val names: List<Mention>)

/**
 * Writes the mentions in a text out, each as an @ and the [name] of the person. Signal sends a mark in their place, so
 * that everyone reads the name they know.
 */
fun spelled(text: String, styles: List<TextSpan>, mentions: List<Mention>, name: (Long) -> String): Spelled {
    if (mentions.isEmpty()) return Spelled(text, styles, emptyList())
    val spelled = StringBuilder()
    val names = ArrayList<Mention>()
    // For every place in the old text its place in the new one.
    val places = IntArray(text.length + 1)
    var at = 0
    fun copyUpTo(end: Int) {
        while (at < end) {
            places[at] = spelled.length
            spelled.append(text[at++])
        }
    }
    for (mention in mentions.sortedBy { it.start }) {
        val end = mention.start + mention.length
        if (mention.start < at || end > text.length) continue
        copyUpTo(mention.start)
        val start = spelled.length
        while (at < end) places[at++] = start
        spelled.append('@').append(name(mention.person))
        names += Mention(start, spelled.length - start, mention.person)
    }
    copyUpTo(text.length)
    places[text.length] = spelled.length
    val moved = styles.mapNotNull { style ->
        val start = places[style.start.coerceIn(0, text.length)]
        val end = places[(style.start + style.length).coerceIn(0, text.length)]
        if (end > start) TextSpan(start, end - start, style.style) else null
    }
    return Spelled(spelled.toString(), moved, names)
}

/** The other way round: puts Signal's mark in the place of each of [names] in a text that was just written. */
fun marked(text: String, names: List<Mention>): Pair<String, List<Mention>> {
    val marked = StringBuilder()
    val mentions = ArrayList<Mention>()
    var at = 0
    for (name in names.sortedBy { it.start }) {
        if (name.start < at || name.start + name.length > text.length) continue
        marked.append(text, at, name.start)
        mentions += Mention(marked.length, 1, name.person)
        marked.append(MENTION_MARK)
        at = name.start + name.length
    }
    marked.append(text, at, text.length)
    // The spaces around a text are not sent.
    val whole = marked.toString()
    val start = whole.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
    return whole.trim() to mentions.map { it.copy(start = it.start - start) }
}
