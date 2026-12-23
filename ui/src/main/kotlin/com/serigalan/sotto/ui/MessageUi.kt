// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.runtime.Immutable

/** How a part of a text looks, as Signal marks it. */
enum class Mark { BOLD, ITALIC, SPOILER, STRIKETHROUGH, MONOSPACE }

/** A part of a text from [start] up to [end], counted as Kotlin's strings are. */
@Immutable
data class Span(val start: Int, val end: Int, val mark: Mark)

@Immutable
data class TextUi(val text: String, val spans: List<Span> = emptyList())

/** The message another one answers: who wrote it, and how it began. */
@Immutable
data class QuoteUi(val author: String, val text: String)

/** How far a message of ours got. */
enum class SentUi { WAITING, SENT, DELIVERED, READ, FAILED }

@Immutable
data class MessageUi(
    val id: Long,
    val mine: Boolean,
    /** Named in groups. */
    val author: String? = null,
    val quote: QuoteUi? = null,
    val photos: List<PhotoUi> = emptyList(),
    val once: OnceUi? = null,
    val voice: VoiceUi? = null,
    val files: List<FileUi> = emptyList(),
    val poll: PollUi? = null,
    val cards: List<CardUi> = emptyList(),
    val text: TextUi? = null,
    val link: PreviewUi? = null,
    /** The place the text links to. */
    val place: Place? = null,
    /** The link to a call in the text. */
    val call: String? = null,
    /** In place of what Sotto cannot show. */
    val note: String? = null,
    /** The emoji others and we reacted with; each once, with its count from two on. */
    val reactions: List<String> = emptyList(),
    val time: String = "",
    val edited: Boolean = false,
    val sent: SentUi? = null,
)

/** What a conversation consists of. */
sealed interface Entry {
    val key: Any

    /** Above the first message of a day. */
    @Immutable
    data class Day(val text: String) : Entry {
        override val key get() = "day:$text"
    }

    /** Above the first message that was not read yet. */
    data object Unread : Entry {
        override val key get() = "unread"
    }

    /** News of the chat, such as a missed call. */
    @Immutable
    data class News(val id: Long, val text: String, val time: String) : Entry {
        override val key get() = id
    }

    @Immutable
    data class Message(val message: MessageUi) : Entry {
        override val key get() = message.id
    }
}

/** What stands at the foot of a conversation. */
sealed interface Foot {
    /** The line to write in. */
    data object Write : Foot

    /** A voice note is being recorded. */
    @Immutable
    data class Recording(val length: String) : Foot

    /** Nobody can write here now. */
    @Immutable
    data class Closed(val why: String) : Foot

    /** Something to answer first, such as whether someone unknown may write. */
    @Immutable
    data class Question(val title: String, val text: String?, val answers: List<AnswerUi>) : Foot
}

/** One of the answers to a [Foot.Question]; the last one is the one to go on with. */
@Immutable
data class AnswerUi(val id: String, val text: String)

@Immutable
data class ChatUi(
    val title: String,
    val subtitle: String? = null,
    /** The newest first. */
    val entries: List<Entry> = emptyList(),
    /** Whether there are older ones than these. */
    val more: Boolean = false,
    val foot: Foot = Foot.Write,
    val large: Boolean = false,
    val enterSends: Boolean = false,
    /** Who is in the call that goes on in this group without us. */
    val running: String? = null,
    val canCall: Boolean = false,
    val canAttach: Boolean = false,
    val playing: PlayingUi? = null,
    /** Who can be mentioned: the other members of a group. */
    val members: List<PersonUi> = emptyList(),
)

@Immutable
data class PersonUi(val id: Long, val name: String)
