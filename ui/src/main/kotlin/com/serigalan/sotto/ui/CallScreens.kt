// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.GlyphButton
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.ListRow
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.Rule
import com.serigalan.kompakt.kit.SecondaryButton
import kotlin.math.roundToInt

/** Something the sound of a call can come from. */
@Immutable
data class RouteUi(val id: Int, val kind: Kind, val name: String) {
    enum class Kind { PHONE, SPEAKER, HEADSET, BLUETOOTH }
}

/** Someone in a call of several. */
@Immutable
data class SpeakerUi(val device: Long, val name: String, val muted: Boolean, val canRemove: Boolean = false)

/** Someone who asks to be let in, and how many do. */
@Immutable
data class AskingUi(val person: Long, val name: String, val count: Int)

@Immutable
data class CallUi(
    val name: String,
    /** How far it is, or how long it goes: "Ruft an…", "2:41". */
    val state: String,
    val phase: Phase,
    /** The phone is locked and may lie in a pocket, so that a tap must not be enough to answer. */
    val locked: Boolean = false,
    val muted: Boolean = false,
    val route: RouteUi.Kind = RouteUi.Kind.PHONE,
    /** There is more to choose from than the phone and its loudspeaker. */
    val manyRoutes: Boolean = false,
    /** Everyone in a call of several; null in a call with one person. */
    val speakers: List<SpeakerUi>? = null,
    val asking: AskingUi? = null,
    /** What stands in place of the others, such as that one has to wait. */
    val notice: String? = null,
) {
    enum class Phase { INCOMING, ON, OVER }
}

open class CallActions {
    open fun back() = Unit
    open fun accept() = Unit
    open fun hangUp() = Unit
    open fun mute(on: Boolean) = Unit
    open fun speaker(on: Boolean) = Unit
    open fun routes() = Unit
    open fun admit(person: Long, yes: Boolean) = Unit
    open fun remove(speaker: SpeakerUi) = Unit
}

@Composable
fun CallScreen(ui: CallUi, on: CallActions) = if (ui.speakers == null || ui.phase == CallUi.Phase.INCOMING) OneScreen(ui, on) else SeveralScreen(ui, on)

/** A call with one person, and any call that rings. */
@Composable
private fun OneScreen(ui: CallUi, on: CallActions) {
    Column(Modifier.fillMaxSize().background(Paper), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(67.dp), Alignment.CenterStart) {
            if (ui.phase != CallUi.Phase.INCOMING) GlyphButton(Glyphs.Back, stringResource(R.string.back_to_chats), on::back, Modifier.padding(start = 6.dp), outlined = false)
        }
        TextMMD(ui.state, Modifier.padding(horizontal = 16.dp), style = KitType.Body, textAlign = TextAlign.Center)
        TextMMD(
            ui.name, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = if (ui.name.length > LONG_NAME) KitType.Title else KitType.TitleLarge, textAlign = TextAlign.Center,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        when (ui.phase) {
            CallUi.Phase.OVER -> Unit
            CallUi.Phase.INCOMING -> if (ui.locked) Pull(on::hangUp, on::accept) else Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.SpaceBetween) {
                RoundButton(Glyphs.Phone, stringResource(R.string.decline_call), on::hangUp, hangUp = true)
                RoundButton(Glyphs.Phone, stringResource(R.string.accept_call), on::accept, filled = true)
            }
            CallUi.Phase.ON -> {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.SpaceBetween) { Controls(ui, on) }
                Spacer(Modifier.height(28.dp))
                RoundButton(Glyphs.Phone, stringResource(R.string.end_call), on::hangUp, hangUp = true)
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

private const val LONG_NAME = 18

/** A call of several: who is there, and what can be done stays at the foot. */
@Composable
private fun SeveralScreen(ui: CallUi, on: CallActions) {
    Screen(ui.name, on::back, ui.state, foot = {
        if (ui.phase == CallUi.Phase.ON) Column(Modifier.fillMaxWidth().background(Paper)) {
            Rule()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.SpaceBetween) {
                Controls(ui, on, small = true)
                RoundButton(Glyphs.Phone, stringResource(R.string.leave), on::hangUp, hangUp = true, small = true)
            }
        }
    }) {
        Column {
            ui.asking?.let { AskingRow(it, on) }
            Box(Modifier.weight(1f)) {
                val people = ui.speakers.orEmpty()
                if (ui.notice != null || people.isEmpty()) EmptyState(ui.notice ?: stringResource(R.string.nobody_in_call))
                else Rows(people.size, { people[it].device }, oneLine = true) { i -> SpeakerRow(people[i], on) }
            }
        }
    }
}

@Composable
private fun SpeakerRow(speaker: SpeakerUi, on: CallActions) = ListRow {
    TextMMD(speaker.name, Modifier.weight(1f), style = KitType.Name, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (speaker.muted) Icon(Glyphs.MicOff, stringResource(R.string.is_muted), Modifier.padding(horizontal = 8.dp).size(24.dp), tint = Ink)
    if (speaker.canRemove) GlyphButton(Glyphs.Close, stringResource(R.string.remove), { on.remove(speaker) })
}

/** Someone waits at the door; several are asked about one after the other. */
@Composable
private fun AskingRow(asking: AskingUi, on: CallActions) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextMMD(stringResource(R.string.wants_to_join, asking.name), Modifier.weight(1f), style = KitType.Name)
            if (asking.count > 1) TextMMD(stringResource(R.string.first_of, asking.count), Modifier.padding(start = 8.dp), style = KitType.BodySmall)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(stringResource(R.string.group_decline), { on.admit(asking.person, false) }, Modifier.weight(1f), ButtonSize.MEDIUM)
            PrimaryButton(stringResource(R.string.admit), { on.admit(asking.person, true) }, Modifier.weight(1f), ButtonSize.MEDIUM)
        }
    }
    Rule(thickness = 1.dp)
}

@Composable
private fun Controls(ui: CallUi, on: CallActions, small: Boolean = false) {
    RoundButton(if (ui.muted) Glyphs.MicOff else Glyphs.Mic, stringResource(R.string.mute_call), { on.mute(!ui.muted) }, filled = ui.muted, small = small, bare = true)
    if (ui.manyRoutes) RoundButton(glyph(ui.route), stringResource(R.string.call_audio), on::routes, filled = ui.route != RouteUi.Kind.PHONE, small = small, bare = true)
    else RoundButton(Glyphs.Speaker, stringResource(R.string.loudspeaker), { on.speaker(ui.route != RouteUi.Kind.SPEAKER) }, filled = ui.route == RouteUi.Kind.SPEAKER, small = small, bare = true)
}

private fun glyph(kind: RouteUi.Kind): ImageVector = when (kind) {
    RouteUi.Kind.PHONE -> Glyphs.Phone
    RouteUi.Kind.SPEAKER -> Glyphs.Speaker
    RouteUi.Kind.HEADSET -> Glyphs.Headset
    RouteUi.Kind.BLUETOOTH -> Glyphs.Bluetooth
}

/** A round button with its name below: black for what is on or begins something, a circle for what ends it. */
@Composable
private fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit, filled: Boolean = false, hangUp: Boolean = false, small: Boolean = false, bare: Boolean = false) {
    Column(
        Modifier.widthIn(min = 72.dp).clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val size = if (small) 56.dp else 72.dp
        Box(Modifier.size(size).then(if (filled) Modifier.background(Ink, CircleShape) else if (bare) Modifier else Modifier.border(2.dp, Ink, CircleShape)), Alignment.Center) {
            Icon(icon, contentDescription = null, Modifier.size(if (small) 28.dp else 32.dp).rotate(if (hangUp) HUNG_UP else 0f), tint = if (filled) Paper else Ink)
        }
        TextMMD(label, Modifier.padding(top = 6.dp), style = KitType.BodySmall, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
    }
}

/** A receiver that lies down. */
private const val HUNG_UP = 135f

/** Pulled to one side it declines, to the other it accepts; let go before the end, it does nothing. */
@Composable
private fun Pull(onDecline: () -> Unit, onAccept: () -> Unit) {
    val decline = stringResource(R.string.decline_call)
    val accept = stringResource(R.string.accept_call)
    val hint = stringResource(R.string.pull_to_answer)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(88.dp).drawBehind {
        val line = 2.dp.toPx()
        drawRoundRect(Ink, cornerRadius = CornerRadius(size.height / 2), style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(line * 4, line * 3))))
    }, Alignment.Center) {
        val far = with(LocalDensity.current) { ((maxWidth - THUMB) / 2 - 8.dp).toPx() }
        var at by remember { mutableFloatStateOf(0f) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            TextMMD(decline, style = KitType.BodySmall)
            TextMMD(accept, style = KitType.BodySmall)
        }
        Box(
            Modifier.offset { IntOffset(at.roundToInt(), 0) }.size(THUMB).background(Ink, CircleShape).semantics { contentDescription = hint }.pointerInput(far) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val end = at
                        at = 0f
                        if (end <= -far * FAR_ENOUGH) onDecline() else if (end >= far * FAR_ENOUGH) onAccept()
                    },
                    onDragCancel = { at = 0f },
                ) { change, by ->
                    change.consume()
                    at = (at + by).coerceIn(-far, far)
                }
            },
            Alignment.Center,
        ) { Icon(Glyphs.Phone, contentDescription = null, Modifier.size(34.dp), tint = Paper) }
    }
}

private const val FAR_ENOUGH = 0.85f
private val THUMB = 68.dp

/** Where the sound of the call comes from. */
@Composable
fun RoutesScreen(routes: List<RouteUi>, chosen: Int?, onBack: () -> Unit, onChoose: (Int) -> Unit) {
    Screen(stringResource(R.string.call_audio), onBack) {
        Menu { for (route in routes) choice(route.name, route.id == chosen) { onChoose(route.id) } }
    }
}

/** Lies above every page while a call goes on, and leads back to it. */
@Composable
fun CallStrip(name: String, state: String, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Paper).clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onOpen)) {
        Row(Modifier.fillMaxWidth().height(45.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Phone, stringResource(R.string.ongoing_call), Modifier.size(22.dp), tint = Ink)
            TextMMD(name, Modifier.weight(1f).padding(horizontal = 10.dp), style = KitType.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextMMD(state, style = KitType.Label, maxLines = 1)
        }
        Rule(thickness = 2.dp)
    }
}

/** A call goes on in this group, and can be joined; [people] are in it. */
@Composable
internal fun RunningStrip(people: String, onJoin: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Paper)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TextMMD(stringResource(R.string.group_call), style = KitType.Label, maxLines = 1)
                TextMMD(people, style = KitType.BodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PrimaryButton(stringResource(R.string.join), onJoin, Modifier.padding(start = 8.dp), size = ButtonSize.SMALL)
        }
        Rule(thickness = 1.dp)
    }
}
