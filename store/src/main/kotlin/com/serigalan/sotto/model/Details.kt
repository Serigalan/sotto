// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Stands in the text of a message where someone is mentioned; [Mention] says who. */
const val MENTION_MARK = '￼'

/** What a message carries besides its text. Kept as JSON; unknown parts of a newer version are skipped. */
@Serializable
data class Details(
    val styles: List<TextSpan> = emptyList(),
    val mentions: List<Mention> = emptyList(),
    val quote: Quote? = null,
    val link: LinkPreview? = null,
    val cards: List<ContactCard> = emptyList(),
    val poll: Poll? = null,
    val event: Event? = null,
    val other: Other? = null,
) {
    fun toJson(): String = FORMAT.encodeToString(serializer(), this)

    companion object {
        val NONE = Details()
        private val FORMAT = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun of(json: String): Details = if (json.isEmpty()) NONE else FORMAT.decodeFromString(serializer(), json)
    }
}

@Serializable
enum class TextStyle { BOLD, ITALIC, SPOILER, STRIKETHROUGH, MONOSPACE }

/** A styled part of a text, counted in UTF-16 units as Kotlin's strings are. */
@Serializable
data class TextSpan(val start: Int, val length: Int, val style: TextStyle)

/** Someone named in a text; [person] is the row of the person, whose name may change. */
@Serializable
data class Mention(val start: Int, val length: Int, val person: Long)

/** The message this one answers. The text is a copy, as the original may be gone. */
@Serializable
data class Quote(
    val author: Long,
    val sentAt: Long,
    val text: String = "",
    val mentions: List<Mention> = emptyList(),
    /** The file it showed, if there was no text. */
    val file: AttachmentKind? = null,
    val poll: Boolean = false,
)

@Serializable
data class LinkPreview(val url: String, val title: String? = null, val about: String? = null)

@Serializable
data class ContactCard(val name: String, val numbers: List<String> = emptyList())

/** A question whose options are voted on; the question itself is the text of the message. */
@Serializable
data class Poll(val options: List<String>, val several: Boolean, val ended: Boolean = false)

/** Something Sotto knows of, but cannot show. */
@Serializable
enum class Other { STICKER, PAYMENT, GIFT, STORY_REPLY, NEWER }

/** News of a chat, kept as what happened and put into words when it is shown. */
@Serializable
sealed interface Event {
    @Serializable
    @SerialName("call")
    data class Call(val video: Boolean = false, val group: Boolean = false, val result: CallResult, /** The same on all devices. */ val id: Long? = null) : Event

    @Serializable
    @SerialName("timer")
    data class Timer(val seconds: Long) : Event

    /** The safety number with this person changed. */
    @Serializable
    @SerialName("key")
    data object NewKey : Event

    @Serializable
    @SerialName("poll-ended")
    data class PollEnded(val question: String) : Event

    /** [by] did something in the group to [people]; [text] is a new name. */
    @Serializable
    @SerialName("group")
    data class Group(val what: GroupNews, val by: Long? = null, val people: List<Long> = emptyList(), val text: String? = null) : Event
}

/** What became of a call, as far as we are concerned; the later one counts when devices tell different things. */
@Serializable
enum class CallResult {
    /** There was a call in a group, and nobody waited for us. */
    NOTED, MISSED, DECLINED, ANSWERED, PLACED,
}

@Serializable
enum class GroupNews {
    CREATED, NAMED, DESCRIBED, ADDED, JOINED, LEFT, REMOVED, INVITED, ASKED, MADE_ADMIN, NO_ADMIN, LINK_CHANGED, SETTINGS_CHANGED, UPDATED,
}
