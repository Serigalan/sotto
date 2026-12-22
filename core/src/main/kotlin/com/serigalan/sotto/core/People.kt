// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.SottoDb

/**
 * The row of a person, added if need be. What names them may be known in parts: when two rows turn out to be the
 * same person, they become one.
 */
fun SottoDb.person(aci: String?, pni: String? = null, number: String? = null): Long {
    require(aci != null || pni != null || number != null) { "nobody" }
    val q = personQueries
    val found = listOfNotNull(
        aci?.let { q.byAci(it).executeAsOneOrNull() },
        pni?.let { q.byPni(it).executeAsOneOrNull() },
        number?.let { q.byNumber(it).executeAsOneOrNull() },
    ).distinctBy { it.id }
    // Two accounts are two people, whatever number they had: a number that moved on leaves its old row.
    val whose = aci ?: found.firstNotNullOfOrNull { it.aci }
    val (same, others) = found.partition { it.aci == null || it.aci == whose }
    for (other in others) q.setIds(other.aci, other.pni.takeIf { it != pni }, other.number.takeIf { it != number }, other.id)
    val first = same.firstOrNull()
    if (first == null) {
        q.add(aci, pni, number)
        return q.lastId().executeAsOne()
    }
    for (other in same.drop(1)) merge(from = other.id, into = first.id)
    val now = q.byId(first.id).executeAsOne()
    val aciNow = now.aci ?: aci
    val pniNow = pni ?: now.pni
    val numberNow = number ?: now.number
    if (aciNow != now.aci || pniNow != now.pni || numberNow != now.number) q.setIds(aciNow, pniNow, numberNow, now.id)
    return now.id
}

/** Before what Signal keeps for a phone number. Whoever was only found by the number has nothing else to be written to. */
const val PNI = "PNI:"

/** What messages to someone are addressed to: the account, or as long as that is not known, the phone number. */
fun SottoDb.addressOf(person: Long): String? = personQueries.byId(person).executeAsOne().let { it.aci ?: it.pni?.let { pni -> PNI + pni } }

fun SottoDb.personAt(address: String, number: String? = null): Long =
    if (address.startsWith(PNI)) person(null, address.removePrefix(PNI), number) else person(address, null, number)

/** Hands everything of one row to another and removes it. */
private fun SottoDb.merge(from: Long, into: Long) {
    val old = personQueries.byId(from).executeAsOne()
    val oldChat = chatQueries.byPerson(from).executeAsOneOrNull()
    val chat = chatQueries.byPerson(into).executeAsOneOrNull()
    if (oldChat != null) {
        if (chat == null) mergeQueries.giveChat(into, oldChat.id)
        else {
            mergeQueries.moveMessages(chat.id, oldChat.id)
            chatQueries.touch(oldChat.active_at, chat.id)
            mergeQueries.dropChat(oldChat.id)
        }
    }
    mergeQueries.moveAuthor(into, from)
    mergeQueries.moveReactions(into, from)
    mergeQueries.moveDeliveries(into, from)
    mergeQueries.moveVotes(into, from)
    mergeQueries.moveMembers(into, from)
    mergeQueries.moveInviter(into, from)
    mergeQueries.moveAdder(into, from)
    personQueries.drop(from)
    val new = personQueries.byId(into).executeAsOne()
    personQueries.setIds(new.aci ?: old.aci, new.pni ?: old.pni, new.number ?: old.number, into)
    if (new.contact_name.isNullOrEmpty()) personQueries.setContact(old.contact_name, new.nickname ?: old.nickname, old.known, into)
    if (new.profile_key == null && old.profile_key != null) personQueries.setProfileKey(old.profile_key, into)
}

/** Keeps the profile key someone showed; true when it was not known yet. */
fun SottoDb.learnProfileKey(person: Long, key: Bytes): Boolean {
    if (key.size != 32) return false
    val known = personQueries.byId(person).executeAsOne().profile_key
    if (known != null && known.contentEquals(key.array)) return false
    personQueries.setProfileKey(key.array, person)
    return true
}
