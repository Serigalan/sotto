// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.JobKind
import com.serigalan.sotto.store.SottoDb
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Something that has to be done later, or again until it works. It is kept in the database, so neither a lost
 * connection nor a restart forgets it. Work of one [lane] is done in order.
 */
@Serializable
sealed interface Work {
    val kind: JobKind
    val lane: String

    /** A message to its recipients, as far as they do not have it yet. */
    @Serializable
    @SerialName("message")
    data class Message(val message: Long, val chat: Long) : Work {
        override val kind get() = JobKind.SEND_MESSAGE
        override val lane get() = "chat:$chat"
    }

    /** Anything else that is said in a chat; [left] are the people who did not get it yet, null for all. */
    @Serializable
    @SerialName("change")
    data class Say(val chat: Long, val sentAt: Long, val change: Change, val left: List<Long>? = null) : Work {
        override val kind get() = JobKind.SEND_CHANGE
        override val lane get() = "chat:$chat"
    }

    @Serializable
    @SerialName("receipt")
    data class Receipts(val person: Long, val receipt: Receipt.Kind, val times: List<Long>) : Work {
        override val kind get() = JobKind.SEND_RECEIPT
        override val lane get() = "receipts:$person"
    }

    /** Tells our other devices what was done here. */
    @Serializable
    @SerialName("sync")
    data class Tell(val news: News) : Work {
        override val kind get() = JobKind.SEND_SYNC
        override val lane get() = "sync"
    }

    /** Asks for a message again that could not be opened. */
    @Serializable
    @SerialName("unopened")
    data class AskAgain(val aci: String, val device: Int, val error: String, val group: String?) : Work {
        override val kind get() = JobKind.RESEND
        override val lane get() = "again:$aci"
    }

    /** Someone could not open a message of ours. */
    @Serializable
    @SerialName("again")
    data class SendAgain(val aci: String, val device: Int, val error: String) : Work {
        override val kind get() = JobKind.RESEND
        override val lane get() = "again:$aci"
    }

    @Serializable
    @SerialName("profile")
    data class ReadProfile(val person: Long) : Work {
        override val kind get() = JobKind.READ_PROFILE
        override val lane get() = "profiles"
    }

    @Serializable
    @SerialName("group")
    data class ReadGroup(val group: String, /** Whose message told of a change, and what revision that led to. */ val by: Long? = null, val revision: Long? = null) : Work {
        val told get() = if (by != null && revision != null) Told(by, revision) else null
        override val kind get() = JobKind.READ_GROUP
        override val lane get() = "group:$group"
    }

    /** What the server knows of a link another device told us of. */
    @Serializable
    @SerialName("call-link")
    data class ReadLink(val key: String) : Work {
        override val kind get() = JobKind.READ_LINK
        override val lane get() = "links"
    }

    /** Contacts, pins and the like as the account keeps them for all its devices. */
    @Serializable
    @SerialName("storage")
    data object ReadStorage : Work {
        override val kind get() = JobKind.READ_STORAGE
        override val lane get() = "storage"
    }

    /** Tells the account what was changed here; see [Shared]. It is read first, so that nothing newer is lost. */
    @Serializable
    @SerialName("share")
    data object WriteStorage : Work {
        override val kind get() = JobKind.WRITE_STORAGE
        override val lane get() = "storage"
    }

    @Serializable
    @SerialName("file")
    data class LoadFile(val attachment: Long) : Work {
        override val kind get() = JobKind.LOAD_FILE
        override val lane get() = "file:${attachment % 3}"
    }

    @Serializable
    @SerialName("keys")
    data object KeepKeys : Work {
        override val kind get() = JobKind.KEEP_KEYS
        override val lane get() = "keys"
    }

    /** Everyone the account knows, for a device that asked. */
    @Serializable
    @SerialName("contacts")
    data object TellContacts : Work {
        override val kind get() = JobKind.SEND_SYNC
        override val lane get() = "sync"
    }

    /** Signal forgets a profile when another phone becomes the main device; it is told once more. */
    @Serializable
    @SerialName("profile-again")
    data object TellProfile : Work {
        override val kind get() = JobKind.WRITE_PROFILE
        override val lane get() = "profile"
    }

    @Serializable
    @SerialName("history")
    data object ReadHistory : Work {
        override val kind get() = JobKind.READ_HISTORY
        override val lane get() = "history"
    }

    fun toJson(): String = FORMAT.encodeToString(serializer(), this)

    companion object {
        private val FORMAT = Json { ignoreUnknownKeys = true }
        fun of(json: String): Work = FORMAT.decodeFromString(serializer(), json)
    }
}

/** Something said in a chat about what is already there. */
@Serializable
sealed interface Change {
    @Serializable
    @SerialName("edit")
    data class Edit(val message: Long, val target: Long) : Change

    @Serializable
    @SerialName("react")
    data class React(val author: String, val target: Long, val emoji: String, val gone: Boolean) : Change

    @Serializable
    @SerialName("delete")
    data class Delete(val target: Long, val author: String? = null) : Change

    @Serializable
    @SerialName("vote")
    data class Vote(val author: String, val target: Long, val choices: List<Int>, val count: Long) : Change

    @Serializable
    @SerialName("close-poll")
    data class ClosePoll(val target: Long) : Change

    @Serializable
    @SerialName("timer")
    data class SetTimer(val seconds: Long, val version: Long?) : Change

    @Serializable
    @SerialName("key")
    data object ShowKey : Change

    /** A group was changed on the server; [change] is what the server signed. */
    @Serializable
    @SerialName("group")
    data class GroupNews(val change: String?) : Change
}

/** What our other devices are told. */
@Serializable
sealed interface News {
    /** What was sent here; [reached] says to whom, and whether sealed. */
    @Serializable
    @SerialName("message")
    data class Message(val message: Long) : News

    @Serializable
    @SerialName("change")
    data class Said(val chat: Long, val sentAt: Long, val change: Change, val reached: Map<String, Boolean>) : News

    @Serializable
    @SerialName("read")
    data class Read(val marks: List<Pair<String, Long>>) : News

    @Serializable
    @SerialName("viewed")
    data class Viewed(val author: String, val sentAt: Long, val once: Boolean) : News

    @Serializable
    @SerialName("answer")
    data class Answered(val aci: String?, val group: String?, val answer: RequestAnswered.Answer) : News

    @Serializable
    @SerialName("read-again")
    data class Changed(val what: ReadAgain.What) : News

    @Serializable
    @SerialName("deleted")
    data class Deleted(@SerialName("aci") val person: String?, val group: String?, val marks: List<Pair<String, Long>>?) : News

    /** Everyone who is blocked, after someone was added or taken off. */
    @Serializable
    @SerialName("blocked")
    data object Blocked : News

    /** A safety number was compared, or no longer counts as compared. */
    @Serializable
    @SerialName("verified")
    data class Verified(val aci: String, val key: String, val verified: Boolean) : News

    /** How a call went that was begun, answered or declined here. */
    @Serializable
    @SerialName("called")
    data class Called(val call: Long, val aci: String?, val group: String?, val outgoing: Boolean, val accepted: Boolean, val at: Long) : News

    /** A link to a call was made or used here. */
    @Serializable
    @SerialName("link")
    data class LinkKept(val key: String) : News

    @Serializable
    @SerialName("ask")
    data class Wanted(val what: Ask.What) : News

    // What a device asks the main one for.
    @Serializable
    @SerialName("choices")
    data object Settings : News

    @Serializable
    @SerialName("keys")
    data object Keys : News
}

/** Puts [work] on the list. The same work waiting already is not added twice when [once] is set. */
fun SottoDb.todo(work: Work, now: Long, due: Long = 0, once: Boolean = false) {
    val data = work.toJson()
    if (once && wireQueries.sameJobs(work.kind, work.lane, data).executeAsOne() > 0) return
    wireQueries.addJob(work.kind, work.lane, data, due, now)
}
