// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringResource
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.MenuRow

/** What announces itself, each with a switch, a sound, a vibration and a content of its own. */
enum class NotifyKind(@param:StringRes val label: Int, val call: Boolean) {
    MESSAGES(R.string.private_messages, false),
    GROUP_MESSAGES(R.string.group_messages, false),
    CALLS(R.string.private_calls, true),
    GROUP_CALLS(R.string.group_calls, true),
}

enum class Strength(@param:StringRes val label: Int) {
    OFF(R.string.off), LIGHT(R.string.vibration_light), MEDIUM(R.string.vibration_medium), STRONG(R.string.vibration_strong),
}

enum class Pattern(@param:StringRes val label: Int) {
    SHORT(R.string.pattern_short), LONG(R.string.pattern_long), DOUBLE(R.string.pattern_double), TRIPLE(R.string.pattern_triple),
}

/** How much a notification says; a call has no message to show. */
enum class Shown { NAME_AND_TEXT, NAME, NOTHING }

/** The sound chosen: one built into the phone, the phone's own choice without a [uri], or none at all. */
@Immutable
data class SoundUi(val title: String = "", val uri: String? = null, val silent: Boolean = false)

@Immutable
data class NotifyUi(
    val on: Boolean = true,
    val sound: SoundUi = SoundUi(),
    val strength: Strength = Strength.OFF,
    val pattern: Pattern = Pattern.DOUBLE,
    val shown: Shown = Shown.NAME_AND_TEXT,
)

@Composable
private fun soundLabel(sound: SoundUi) = when {
    sound.silent -> stringResource(R.string.silent)
    sound.uri == null || sound.title.isBlank() -> stringResource(R.string.system_default)
    else -> sound.title
}

private fun shownLabel(kind: NotifyKind, shown: Shown) = when (shown) {
    Shown.NAME_AND_TEXT -> R.string.name_and_message
    Shown.NAME -> if (kind.call) R.string.caller_name else R.string.name_only
    Shown.NOTHING -> if (kind.call) R.string.no_caller_name else R.string.no_name_or_message
}

private fun soundTitle(kind: NotifyKind) = if (kind.call) R.string.ringtone else R.string.sound

/** How a kind is set, on one line and short enough for the overview. */
@Composable
private fun summary(its: NotifyUi): String = if (!its.on) stringResource(R.string.off) else listOfNotNull(
    if (!its.sound.silent && its.sound.uri == null) stringResource(R.string.sound_default) else soundLabel(its.sound),
    if (its.strength == Strength.OFF) null else stringResource(its.strength.label),
    stringResource(
        when (its.shown) {
            Shown.NAME_AND_TEXT -> R.string.name_and_text
            Shown.NAME -> R.string.caller_name
            Shown.NOTHING -> R.string.no_caller_name
        },
    ),
).joinToString(" · ")

/** The kinds of notifications, each saying how it is set. */
@Composable
fun NotificationsScreen(kinds: Map<NotifyKind, NotifyUi>, onBack: () -> Unit, onOpen: (NotifyKind) -> Unit) {
    Screen(stringResource(R.string.notifications), onBack) {
        val rows = kinds.map { (kind, its) -> kind to summary(its) }
        Menu { for ((kind, summary) in rows) page(kind.label, summary) { onOpen(kind) } }
    }
}

/** One kind: its switch, and below it the rest while it is on. */
@Composable
fun NotifyScreen(
    kind: NotifyKind, its: NotifyUi, onBack: () -> Unit, onTurn: (Boolean) -> Unit,
    onSound: () -> Unit, onVibration: () -> Unit, onShown: () -> Unit,
) {
    Screen(stringResource(kind.label), onBack, stringResource(R.string.notifications)) {
        val sound = soundLabel(its.sound)
        val vibration = listOfNotNull(stringResource(its.strength.label), if (its.strength == Strength.OFF) null else stringResource(its.pattern.label)).joinToString(" · ")
        val shown = stringResource(shownLabel(kind, its.shown))
        Menu {
            switch(R.string.notify, its.on, onChange = onTurn)
            if (its.on) {
                page(soundTitle(kind), sound, onSound)
                page(R.string.vibration, vibration, onVibration)
                page(R.string.content, shown, onShown)
            }
        }
    }
}

/** The phone's own sound, none, or one of [sounds], which are built into the phone. */
@Composable
fun SoundScreen(kind: NotifyKind, chosen: SoundUi, sounds: List<SoundUi>, onBack: () -> Unit, onChoose: (SoundUi) -> Unit) {
    Screen(stringResource(soundTitle(kind)), onBack, stringResource(kind.label)) {
        val all = listOf(SoundUi(), SoundUi(silent = true)) + sounds
        Rows(all.size, { i -> all[i].uri ?: i }) { i ->
            val sound = all[i]
            ChoiceRow(soundLabel(sound), sound.silent == chosen.silent && sound.uri == chosen.uri, { onChoose(sound) })
        }
    }
}

/** Strength and pattern, each on a page of its own; how it vibrates only matters while it does. */
@Composable
fun VibrationScreen(kind: NotifyKind, its: NotifyUi, onBack: () -> Unit, onStrength: () -> Unit, onPattern: () -> Unit) {
    Screen(stringResource(R.string.vibration), onBack, stringResource(kind.label)) {
        val strength = stringResource(its.strength.label)
        val pattern = stringResource(its.pattern.label)
        Menu {
            page(R.string.vibration_strength, strength, onStrength)
            if (its.strength != Strength.OFF) row("pattern") { MenuRow(stringResource(R.string.vibration_pattern), onPattern, pattern) }
        }
    }
}

@Composable
fun StrengthScreen(chosen: Strength, onBack: () -> Unit, onChoose: (Strength) -> Unit) {
    Screen(stringResource(R.string.vibration_strength), onBack, stringResource(R.string.vibration)) {
        Rows(Strength.entries.size) { i -> Strength.entries[i].let { ChoiceRow(stringResource(it.label), it == chosen, { onChoose(it) }) } }
    }
}

@Composable
fun PatternScreen(chosen: Pattern, onBack: () -> Unit, onChoose: (Pattern) -> Unit) {
    Screen(stringResource(R.string.vibration_pattern), onBack, stringResource(R.string.vibration)) {
        Rows(Pattern.entries.size) { i -> Pattern.entries[i].let { ChoiceRow(stringResource(it.label), it == chosen, { onChoose(it) }) } }
    }
}

@Composable
fun ShownScreen(kind: NotifyKind, chosen: Shown, onBack: () -> Unit, onChoose: (Shown) -> Unit) {
    Screen(stringResource(R.string.content), onBack, stringResource(kind.label)) {
        val all = Shown.entries.filter { !kind.call || it != Shown.NAME_AND_TEXT }
        Rows(all.size) { i -> ChoiceRow(stringResource(shownLabel(kind, all[i])), all[i] == chosen, { onChoose(all[i]) }) }
    }
}
