// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

/** Someone named in a text that is being written; the part of the text begins with the @. */
data class NamedUi(val start: Int, val end: Int, val person: Long)

/** The part of a text after an @, up to the cursor, by which someone is looked for. */
internal data class Asked(val start: Int, val name: String)

/**
 * Keeps names in their place while the text changes around them. [cursor] is where the change ended. A name that is
 * changed itself becomes an ordinary part of the text again.
 */
internal fun moved(named: List<NamedUi>, old: String, new: String, cursor: Int): List<NamedUi> {
    if (named.isEmpty() || old == new) return named
    // What is behind the cursor was there before, unless the text was replaced as a whole.
    val behind = (new.length - cursor).takeIf { it in 0..old.length && old.endsWith(new.substring(cursor)) } ?: old.commonSuffixWith(new).length
    val before = old.commonPrefixWith(new).length.coerceAtMost(minOf(old.length, new.length) - behind)
    val shift = new.length - old.length
    return named.mapNotNull {
        when {
            it.end <= before -> it
            it.start >= old.length - behind -> it.copy(start = it.start + shift, end = it.end + shift)
            else -> null
        }
    }
}

/** Whether someone is being looked for at the cursor. An @ within a word, as in an e-mail address, does not count. */
internal fun asked(text: String, cursor: Int, named: List<NamedUi>): Asked? {
    val at = text.lastIndexOf('@', cursor - 1)
    if (at < 0 || cursor - at > MOST_ASKED) return null
    if (at > 0 && text[at - 1].isLetterOrDigit()) return null
    if (named.any { at < it.end && cursor > it.start }) return null
    val name = text.substring(at + 1, cursor)
    return if ('\n' in name) null else Asked(at, name)
}

/** The people whose name, or a part of it, begins as [name] does. */
internal fun matching(people: List<PersonUi>, name: String): List<PersonUi> {
    val wanted = name.trim()
    if (wanted.isEmpty()) return people
    return people.filter { person ->
        person.name.startsWith(wanted, ignoreCase = true) || person.name.split(' ').any { it.startsWith(wanted, ignoreCase = true) }
    }
}

/** Names written out in full after an @ count as well. Longer names go first, so that "Ada" does not take "Ada Lovelace". */
internal fun withWrittenOut(text: String, named: List<NamedUi>, people: List<PersonUi>): List<NamedUi> {
    val all = named.toMutableList()
    for (person in people.filter { it.name.isNotEmpty() }.sortedByDescending { it.name.length }) {
        var at = text.indexOf("@" + person.name)
        while (at >= 0) {
            val end = at + 1 + person.name.length
            val whole = (at == 0 || !text[at - 1].isLetterOrDigit()) && (end == text.length || !text[end].isLetterOrDigit())
            if (whole && all.none { at < it.end && end > it.start }) all += NamedUi(at, end, person.id)
            at = text.indexOf("@" + person.name, end)
        }
    }
    return all.sortedBy { it.start }
}

private const val MOST_ASKED = 40
