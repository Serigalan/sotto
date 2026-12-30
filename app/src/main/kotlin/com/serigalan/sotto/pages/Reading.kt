// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.spelled
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.NamedUi
import com.serigalan.sotto.ui.QuoteUi
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.Words

/** How a message looks above the line in which it is answered. */
internal fun SottoDb.quoteOf(message: Long, words: Words): QuoteUi? {
    val row = messageQueries.byId(message).executeAsOneOrNull() ?: return null
    val names = Names(this, words)
    return QuoteUi(names.of(row.author), summaryOf(message, words, names))
}

internal fun SottoDb.summaryOf(message: Long, words: Words, names: Names = Names(this, words)): String {
    val row = messageQueries.byId(message).executeAsOneOrNull() ?: return ""
    val file = attachmentQueries.of(message).executeAsList().firstOrNull { it.content_type != LONG_TEXT }?.kind
    return words.summary(row.kind, row.body, row.details, file, row.viewed != null, names)
}

/** The text of a message as it is written, with the names of those mentioned in it. */
internal fun SottoDb.writtenAs(message: Long, words: Words): Pair<String, List<NamedUi>>? {
    val row = messageQueries.byId(message).executeAsOneOrNull() ?: return null
    val spelled = spelled(row.body, row.details.styles, row.details.mentions, Names(this, words)::mentioned)
    return spelled.text to spelled.names.map { NamedUi(it.start, it.start + it.length, it.person) }
}

/** The message another one answers, if it is still there. */
internal fun SottoDb.quotedBy(message: Long): Long? {
    val row = messageQueries.byId(message).executeAsOneOrNull() ?: return null
    val quote = row.details.quote ?: return null
    return messageQueries.namedIn(row.chat, quote.author, quote.sentAt).executeAsOneOrNull()
}
