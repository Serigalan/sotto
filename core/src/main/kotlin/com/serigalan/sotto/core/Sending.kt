// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store

/** Uploads files, so that a message can name them. */
fun interface Uploads {
    /** Where Signal keeps the file now; null when it did not work this time. */
    suspend fun upload(attachment: Long): Bytes?
}

/** Brings what was said to the others and to our own devices. */
class Sending(private val store: Store, private val post: Post, private val uploads: Uploads, private val clock: Clock, private val times: Times) {

    private class Plan(val people: Map<Long, String>, val group: GroupRef?, val content: ChatContent, val sentAt: Long, val since: Long)

    suspend fun message(work: Work.Message): Outcome {
        if (!uploadFiles(work.message)) return tooOld(work) ?: Outcome.Again()
        val plan = store.read {
            val row = messageQueries.byId(work.message).executeAsOneOrNull() ?: return@read null
            val waiting = messageQueries.deliveries(row.id).executeAsList().filter { it.state == MessageState.WAITING }
            val people = waiting.mapNotNull { d -> d.address?.let { d.person to it } }.toMap()
            val group = groupRef(row.chat)
            Plan(people, group, Written(group, draftOf(row)), row.sent_at, row.received_at)
        } ?: return Outcome.Done
        // Not read from the server yet: nobody knows who is in it.
        if (plan.group != null && plan.people.isEmpty() && store.read { grpQueries.byId(plan.group.id).executeAsOne().revision } < 0) return Outcome.Again()
        val results = deliver(plan.people, plan.group, plan.content, plan.sentAt)
        val again = store.write {
            for ((person, sent) in results) record(work.message, person, sent)
            if (plan.people.isEmpty() && others(work.chat).isEmpty()) messageQueries.setState(MessageState.READ, work.message)
            settle(work.message)
            val waits = results.values.filterIsInstance<Sent.Later>()
            if (waits.isEmpty()) {
                messageQueries.startTimer(clock.now(), work.message)
                todo(Work.Tell(News.Message(work.message)), clock.now())
                null
            } else Outcome.Again(waits.mapNotNull { it.wait }.maxOrNull())
        }
        return if (again == null) Outcome.Done else tooOld(work) ?: again
    }

    /** Sees to it that Signal has the files of a message, before the message names them. */
    private suspend fun uploadFiles(message: Long): Boolean {
        val files = store.read { attachmentQueries.of(message).executeAsList().filter { it.remote == null } }
        for (file in files) {
            val remote = uploads.upload(file.id) ?: return false
            store.write { attachmentQueries.setRemote(remote.array, file.id) }
        }
        return true
    }

    /** After a day without getting through a message counts as not sent, and the user decides. */
    private suspend fun tooOld(work: Work.Message): Outcome? = store.write {
        val row = messageQueries.byId(work.message).executeAsOneOrNull() ?: return@write Outcome.Done
        if (clock.now() - row.received_at < GIVE_UP) return@write null
        messageQueries.giveUp(work.message)
        messageQueries.setState(MessageState.FAILED, work.message)
        Outcome.Done
    }

    private fun SottoDb.record(message: Long, person: Long, sent: Sent) {
        when (sent) {
            is Sent.Done -> messageQueries.setSent(MessageState.SENT, sent.sealed, message, person)
            is Sent.Later -> Unit
            Sent.Gone -> {
                personQueries.setGone(true, clock.now(), person)
                messageQueries.setSent(MessageState.FAILED, false, message, person)
            }
            Sent.NewKey, is Sent.Refused -> messageQueries.setSent(MessageState.FAILED, false, message, person)
        }
    }

    private suspend fun deliver(people: Map<Long, String>, group: GroupRef?, content: ChatContent, sentAt: Long, how: How = How.NORMAL): Map<Long, Sent> {
        if (people.isEmpty()) return emptyMap()
        if (group == null) return people.mapValues { (_, aci) -> post.toPerson(aci, content, sentAt, how) }
        val results = post.toGroup(group, people.values.toList(), content, sentAt, how)
        return people.mapValues { (_, aci) -> results[aci] ?: Sent.Later() }
    }

    suspend fun say(work: Work.Say): Outcome {
        if (work.change is Change.Edit && !uploadFiles(work.change.message)) return Outcome.Again()
        val plan = store.read {
            val content = contentOf(work.chat, work.change) ?: return@read null
            val left = work.left ?: others(work.chat)
            Plan(left.mapNotNull { p -> addressOf(p)?.let { p to it } }.toMap(), content.group, content, work.sentAt, 0)
        } ?: return Outcome.Done
        val how = if (work.change is Change.ShowKey) How.QUIET else How.NORMAL
        val results = deliver(plan.people, plan.group, plan.content, plan.sentAt, how)
        val later = results.filterValues { it is Sent.Later }
        if (later.isNotEmpty() && clock.now() - work.sentAt < GIVE_UP) {
            val wait = later.values.mapNotNull { (it as Sent.Later).wait }.maxOrNull()
            return Outcome.Rest(work.copy(left = later.keys.toList()), wait)
        }
        val reached = HashMap<String, Boolean>()
        for ((person, sent) in results) if (sent is Sent.Done) reached[plan.people.getValue(person)] = sent.sealed
        store.write { todo(Work.Tell(News.Said(work.chat, work.sentAt, work.change, reached)), clock.now()) }
        return Outcome.Done
    }

    suspend fun receipts(work: Work.Receipts): Outcome {
        val aci = store.read { personQueries.byId(work.person).executeAsOneOrNull()?.takeIf { !it.blocked }?.aci } ?: return Outcome.Done
        return outcome(post.toPerson(aci, Receipt(work.receipt, work.times), times.next(), How.QUIET))
    }

    suspend fun askAgain(work: Work.AskAgain): Outcome =
        outcome(post.toPerson(work.aci, Unopened(Bytes.ofBase64(work.error)), times.next(), How.QUIET))

    suspend fun sendAgain(work: Work.SendAgain): Outcome =
        outcome(post.again(Unopened(Bytes.ofBase64(work.error)), Sender(work.aci, work.device)))

    suspend fun tell(work: Work.Tell): Outcome {
        val content = store.read { syncOf(work.news) } ?: return Outcome.Done
        return outcome(post.toOwnDevices(content, times.next()))
    }

    private fun outcome(sent: Sent): Outcome = if (sent is Sent.Later) Outcome.Again(sent.wait) else Outcome.Done

    private fun SottoDb.syncOf(news: News): SyncContent? = when (news) {
        is News.Message -> messageQueries.byId(news.message).executeAsOneOrNull()?.let { row ->
            val chat = chatQueries.byId(row.chat).executeAsOne()
            val reached = messageQueries.deliveries(row.id).executeAsList()
                .filter { it.state != MessageState.WAITING && it.state != MessageState.FAILED }
                .mapNotNull { d -> d.address?.let { it to d.was_sealed } }.toMap()
            SentCopy(
                to = chat.person?.let(::addressOf), sentAt = row.sent_at, content = Written(groupRef(row.chat), draftOf(row)), reached = reached,
                timerSince = row.expires_at?.let { it - row.timer * 1000 },
            )
        }
        is News.Said -> contentOf(news.chat, news.change)?.let {
            SentCopy(chatQueries.byId(news.chat).executeAsOne().person?.let(::addressOf), news.sentAt, it, news.reached)
        }
        is News.Read -> ReadCopy(news.marks.map { Mark(it.first, it.second) })
        News.Blocked -> BlockedList(
            personQueries.blocked().executeAsList().mapNotNull(::aciOrNull),
            personQueries.blocked().executeAsList().mapNotNull { personQueries.byId(it).executeAsOne().takeIf { p -> p.aci == null }?.number },
            grpQueries.blocked().executeAsList(),
        )
        is News.Verified -> VerifiedCopy(news.aci, Bytes.ofBase64(news.key), news.verified)
        is News.Viewed -> Mark(news.author, news.sentAt).let { if (news.once) OnceOpened(it) else ViewedCopy(listOf(it)) }
        is News.Answered -> RequestAnswered(news.aci, news.group, news.answer)
        is News.Changed -> ReadAgain(news.what)
        is News.Deleted -> DeletedForMe(listOf(DeletedForMe.Gone(news.person, news.group, news.marks?.map { Mark(it.first, it.second) })))
        is News.Called -> CallCopy(news.call, news.aci, news.group, null, video = false, news.outgoing, news.accepted, news.at)
        is News.LinkKept -> callLinkQueries.linkByKey(news.key).executeAsOneOrNull()?.let { CallLinkCopy(Bytes.ofBase64(it.key), it.admin_key?.let(::Bytes)) }
        is News.Wanted -> Ask(news.what)
        News.Settings -> Choices(readReceipts = this[Choice.READ_RECEIPTS] ?: true, typing = this[Choice.TYPING] ?: true, linkPreviews = null)
        News.Keys -> this[Account.POOL]?.let { AccountKeys(it, this[Account.MEDIA_KEY]) }
    }

    private companion object {
        const val GIVE_UP = 24 * 3_600_000L
    }
}
