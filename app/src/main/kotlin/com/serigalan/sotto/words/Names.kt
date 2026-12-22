// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.get
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.R

/** The names of people, looked up once each while something is read from the database. */
class Names(private val db: SottoDb, private val words: Words) {
    val self: Long = db[Account.SELF] ?: -1
    private val known = HashMap<Long, String?>()

    private fun name(person: Long): String? = known.getOrPut(person) { db.personQueries.nameOf(person).executeAsOneOrNull()?.ifEmpty { null } }

    /** "You" for ourselves. */
    fun of(person: Long): String = if (person == self) words.text(R.string.you) else name(person) ?: words.text(R.string.unknown)

    /** As someone is mentioned in a text; there we have a name like everyone else. */
    fun mentioned(person: Long): String = name(person) ?: words.text(if (person == self) R.string.you else R.string.unknown)

    /** The first name, where there is little room. */
    fun short(person: Long): String = of(person).let { name -> if (person == self) name else name.substringBefore(' ') }

    /** The name of a chat: of the person, of the group, or of the notes to ourselves. */
    fun chat(person: Long?, title: String?): String = when {
        person == self -> words.text(R.string.note_to_self)
        !title.isNullOrBlank() -> title
        else -> words.text(if (person == null) R.string.group else R.string.unknown)
    }
}
