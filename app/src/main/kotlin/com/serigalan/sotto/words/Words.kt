// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import android.content.Context
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.serigalan.sotto.core.HistoryStep
import com.serigalan.sotto.core.LinkStep
import com.serigalan.sotto.core.spelled
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.Other
import com.serigalan.sotto.ui.R
import java.text.NumberFormat

/** Puts what the database holds into words: nothing there is kept in a language. */
class Words(private val context: Context, now: () -> Long) {
    val times = Times(context, now)

    fun text(@StringRes id: Int, vararg gaps: Any): String = context.getString(id, *gaps)

    fun count(@PluralsRes id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    /** "+49 1515 550100" */
    fun number(e164: String): String = PhoneNumberUtils.formatNumber(e164, "") ?: e164

    /** A number however it is written, as Signal names it; one without a country is taken for one of the phone's own. */
    fun e164(number: String): String? {
        val country = context.getSystemService(TelephonyManager::class.java)?.networkCountryIso?.ifEmpty { null } ?: context.resources.configuration.locales[0].country
        return PhoneNumberUtils.formatNumberToE164(number, country.uppercase())
    }

    /** "1.5×" */
    fun speed(speed: Float): String = NumberFormat.getInstance(context.resources.configuration.locales[0]).format(speed) + "×"

    /** "1.2 MB" */
    fun size(bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

    /** "PDF · 1.2 MB" */
    fun about(contentType: String, name: String?, bytes: Long): String {
        val ending = name?.substringAfterLast('.', "")?.takeIf { it.length in 1..5 } ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(contentType)
        return listOfNotNull(ending?.uppercase(), size(bytes)).joinToString(" · ")
    }

    /** What a message is, in one line, as for the list of chats, a notification or a quote. */
    fun summary(kind: MessageKind, body: String, details: Details, file: AttachmentKind?, viewOnce: Boolean, names: Names): String {
        details.event?.let { return event(it, names) }
        val text = spelled(body, emptyList(), details.mentions, names::mentioned).text.replace('\n', ' ').trim()
        return when {
            kind == MessageKind.POLL -> text(R.string.poll_of, text)
            viewOnce -> text(R.string.view_once_photo)
            text.isNotEmpty() -> text
            file != null -> file(file)
            details.cards.isNotEmpty() -> details.cards.first().name.ifEmpty { text(R.string.contact) }
            else -> details.other?.let(::other) ?: text(R.string.message)
        }
    }

    fun file(kind: AttachmentKind): String = text(
        when (kind) {
            AttachmentKind.PHOTO -> R.string.photo
            AttachmentKind.VOICE -> R.string.voice_note
            AttachmentKind.FILE -> R.string.file
        },
    )

    /** Something Sotto cannot show, and where it can be seen. */
    fun other(other: Other): String = when (other) {
        Other.STICKER -> text(R.string.sticker)
        Other.PAYMENT -> text(R.string.only_in_signal, text(R.string.payment))
        Other.GIFT -> text(R.string.only_in_signal, text(R.string.gift))
        Other.STORY_REPLY -> text(R.string.story_reply)
        Other.NEWER -> text(R.string.newer)
    }

    fun event(event: Event, names: Names): String = when (event) {
        is Event.Call -> when {
            event.group -> text(if (event.result == CallResult.MISSED) R.string.group_call_missed else R.string.group_call)
            else -> text(
                when (event.result) {
                    CallResult.MISSED -> R.string.call_missed
                    CallResult.ANSWERED -> R.string.call_answered
                    CallResult.DECLINED -> R.string.call_declined
                    CallResult.PLACED -> R.string.call_placed
                    CallResult.NOTED -> R.string.ongoing_call
                },
            )
        }
        is Event.Timer -> if (event.seconds == 0L) text(R.string.timer_off) else text(R.string.timer_set, times.span(event.seconds))
        Event.NewKey -> text(R.string.key_changed)
        is Event.PollEnded -> text(R.string.poll_ended, event.question)
        is Event.Group -> group(event, names)
    }

    private fun group(event: Event.Group, names: Names): String {
        val people = event.people.joinToString(", ", transform = names::of).ifEmpty { text(R.string.unknown) }
        val by = event.by
        if (by != null && by != names.self && event.people == listOf(names.self)) when (event.what) {
            GroupNews.ADDED -> return text(R.string.group_added_you, names.of(by))
            GroupNews.INVITED -> return text(R.string.group_invited_you, names.of(by))
            else -> Unit
        }
        return when (event.what) {
            GroupNews.CREATED -> text(R.string.group_created)
            GroupNews.NAMED -> text(R.string.group_named, event.text.orEmpty())
            GroupNews.DESCRIBED -> text(R.string.group_described)
            GroupNews.ADDED -> text(R.string.group_added, people)
            GroupNews.JOINED -> text(R.string.group_joined, people)
            GroupNews.LEFT -> if (event.people == listOf(names.self)) text(R.string.group_you_left) else text(R.string.group_left, people)
            GroupNews.REMOVED -> text(R.string.group_removed, people)
            GroupNews.INVITED -> text(R.string.group_invited, people)
            GroupNews.ASKED -> text(R.string.group_asked, people)
            GroupNews.MADE_ADMIN -> text(R.string.group_made_admin, people)
            GroupNews.NO_ADMIN -> text(R.string.group_no_admin, people)
            GroupNews.LINK_CHANGED -> text(R.string.group_link_changed)
            GroupNews.SETTINGS_CHANGED -> text(R.string.group_settings_changed)
            GroupNews.UPDATED -> text(R.string.group_updated)
        }
    }

    fun history(step: HistoryStep): String = when (step) {
        HistoryStep.Waiting -> text(R.string.history_waiting)
        is HistoryStep.Loading -> text(R.string.history_loading, step.percent)
        is HistoryStep.Reading -> text(R.string.history_reading, step.messages)
    }

    fun failed(why: LinkStep.Why): String = text(
        when (why) {
            LinkStep.Why.OFFLINE -> R.string.link_offline
            LinkStep.Why.EXPIRED -> R.string.link_expired
            LinkStep.Why.TOO_MANY_DEVICES -> R.string.link_too_many
            LinkStep.Why.OUTDATED -> R.string.link_outdated
            LinkStep.Why.OTHER -> R.string.link_other
        },
    )
}
