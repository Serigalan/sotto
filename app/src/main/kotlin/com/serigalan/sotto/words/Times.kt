// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import android.content.Context
import android.text.format.DateFormat
import com.serigalan.sotto.ui.R
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Puts times into words, in the language and with the clock of the phone. */
class Times(private val context: Context, private val now: () -> Long, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    private val locale get() = context.resources.configuration.locales[0]
    private fun shape(skeleton: String) = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    private fun dateTime(at: Long) = Instant.ofEpochMilli(at).atZone(zone())
    private fun today(): LocalDate = dateTime(now()).toLocalDate()

    fun date(at: Long): LocalDate = dateTime(at).toLocalDate()

    /** "09:12" */
    fun clock(at: Long): String = dateTime(at).format(shape(if (DateFormat.is24HourFormat(context)) "Hm" else "hm"))

    /** As the list of chats tells when something was last said: the time today, then the day. */
    fun short(at: Long): String {
        val date = date(at)
        val today = today()
        return when {
            date >= today -> clock(at)
            date == today.minusDays(1) -> context.getString(R.string.yesterday)
            date.year == today.year -> date.format(shape("dMMM"))
            else -> date.format(shape("dMyy"))
        }
    }

    /** As the line above the first message of a day. */
    fun day(date: LocalDate): String {
        val today = today()
        return when {
            date == today -> context.getString(R.string.today)
            date == today.minusDays(1) -> context.getString(R.string.yesterday)
            date.year == today.year -> date.format(shape("EEEdMMM"))
            else -> date.format(shape("dMMMyyyy"))
        }
    }

    /** "21. Dez., 09:14", and only the time today. */
    fun full(at: Long): String {
        val date = date(at)
        return if (date == today()) clock(at) else date.format(shape(if (date.year == today().year) "dMMM" else "dMMMyyyy")) + ", " + clock(at)
    }

    /** "2:05", for sounds and calls. */
    fun length(millis: Long): String {
        val seconds = (millis + 500) / 1000
        return if (seconds < 3600) "%d:%02d".format(seconds / 60, seconds % 60) else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    /** How long until the words for days change. */
    fun untilMidnight(): Long = Duration.between(Instant.ofEpochMilli(now()), today().plusDays(1).atStartOfDay(zone())).toMillis().coerceAtLeast(1)

    /** "1 Wo.", in the largest unit that comes out even. */
    fun span(seconds: Long): String {
        val (unit, label) = UNITS.first { seconds % it.first == 0L && seconds >= it.first || it.first == 1L }
        return context.getString(label, seconds / unit)
    }

    /** As [span], but only roughly: "12 Min." for 743 seconds. */
    fun about(seconds: Long): String {
        val (unit, label) = UNITS.first { seconds >= it.first || it.first == 1L }
        return context.getString(label, seconds / unit)
    }

    private companion object {
        val UNITS = listOf(604_800L to R.string.weeks, 86_400L to R.string.days, 3_600L to R.string.hours, 60L to R.string.minutes, 1L to R.string.seconds)
    }
}
