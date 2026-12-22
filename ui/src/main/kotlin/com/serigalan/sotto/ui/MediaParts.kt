// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.CheckMark
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.RadioMark

/** The room for what is inside a message. */
private val INSIDE = WIDEST - 20.dp

private fun Modifier.tapped(description: String? = null, onClick: () -> Unit) =
    clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
        .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)

/**
 * The photos of a message: one across its whole width, several side by side in pairs. Their size is known from the
 * message, so nothing moves when they are loaded.
 */
@Composable
internal fun Photos(photos: List<PhotoUi>, on: ChatActions) {
    if (photos.size == 1) {
        val photo = photos.single()
        val ratio = ratioOf(photo).coerceIn(0.6f, 3f)
        Photo(photo, INSIDE, ratio, on)
        return
    }
    val side = (INSIDE - 6.dp) / 2
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (pair in photos.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (photo in pair) Photo(photo, side, 1f, on) }
    }
}

private fun ratioOf(photo: PhotoUi) = if (photo.width > 0 && photo.height > 0) photo.width.toFloat() / photo.height else 4f / 3

@Composable
private fun Photo(photo: PhotoUi, width: Dp, ratio: Float, on: ChatActions) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.width(width).aspectRatio(ratio).clip(shape).border(1.dp, Ink, shape)
            .tapped(stringResource(R.string.photo)) { if (photo.presence == Presence.OFFERED) on.load(photo.id) else if (photo.presence == Presence.HERE) on.photo(photo.id) },
        contentAlignment = Alignment.Center,
    ) {
        if (photo.presence == Presence.HERE) {
            val picture by LocalPictures.current.of(photo.id, with(LocalDensity.current) { width.roundToPx() })
            picture?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        } else Absent(photo.presence, photo.size)
    }
}

/** In the place of something that is not on the phone. */
@Composable
private fun Absent(presence: Presence, size: String) {
    Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (presence == Presence.OFFERED) Icon(Glyphs.Download, contentDescription = null, tint = Ink, modifier = Modifier.size(28.dp))
        val text = when (presence) {
            Presence.OFFERED -> size
            Presence.LOADING -> stringResource(R.string.loading)
            else -> stringResource(R.string.no_longer_there)
        }
        TextMMD(text, style = KitType.BodySmall, textAlign = TextAlign.Center)
    }
}

/** A file: its name, what it is, and a sign of whether it is here. */
@Composable
internal fun FileLine(file: FileUi, on: ChatActions) {
    Row(Modifier.width(INSIDE).tapped { on.file(file.id) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (file.presence == Presence.OFFERED) Glyphs.Download else Glyphs.File, contentDescription = null, tint = Ink, modifier = Modifier.size(30.dp))
        Column(Modifier.padding(start = 10.dp)) {
            TextMMD(file.name, style = KitType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = when (file.presence) {
                Presence.LOADING -> stringResource(R.string.loading)
                Presence.GONE -> stringResource(R.string.no_longer_there)
                else -> file.detail
            }
            TextMMD(detail, style = KitType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A voice note: its length in a frame, and while it plays how far it is and how fast it goes. */
@Composable
internal fun VoiceLine(voice: VoiceUi, playing: PlayingUi?, on: ChatActions) {
    val now = playing?.takeIf { it.id == voice.id }
    Row(Modifier.width(INSIDE).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (voice.presence == Presence.GONE) {
            TextMMD(stringResource(R.string.voice_note_gone), style = KitType.Body.copy(fontStyle = FontStyle.Italic))
            return@Row
        }
        val icon: ImageVector = if (now != null) Glyphs.Stop else if (voice.presence == Presence.HERE) Glyphs.Play else Glyphs.Download
        val action = stringResource(if (now != null) R.string.stop else R.string.play)
        Box(Modifier.size(40.dp).tapped(action) { on.play(voice.id) }, contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Ink, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(3.dp))
        if (now == null) {
            TextMMD(stringResource(if (voice.presence == Presence.LOADING) R.string.loading else R.string.voice_note), Modifier.weight(1f), style = KitType.Body, maxLines = 1)
            if (voice.length.isNotEmpty()) Framed(voice.length)
        } else Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val faster = stringResource(R.string.speed, now.speed)
                Box(Modifier.tapped(faster) { on.speed() }) { Framed(now.speed, bold = true) }
                TextMMD(stringResource(R.string.of_length, now.at, now.length), Modifier.weight(1f), style = KitType.Body, textAlign = TextAlign.End, maxLines = 1)
            }
            Progress(now.part, Modifier.padding(top = 5.dp))
        }
    }
}

@Composable
private fun Framed(text: String, bold: Boolean = false) {
    TextMMD(
        text, Modifier.border(if (bold) 2.dp else 1.dp, Ink, RoundedCornerShape(6.dp)).padding(horizontal = if (bold) 9.dp else 6.dp, vertical = 2.dp),
        style = if (bold) KitType.Label else KitType.BodySmall, maxLines = 1,
    )
}

/** How much of something is over, as a bar. */
@Composable
internal fun Progress(part: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val line = 1.dp.toPx()
        drawRect(Ink, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), style = Stroke(line))
        drawRect(Ink, size = Size(size.width * part.coerceIn(0f, 1f), size.height))
    }
}

/** A photo that can be seen once: a button until it was, then a plain line. */
@Composable
internal fun Once(once: OnceUi, onView: () -> Unit) {
    when (once) {
        OnceUi.PHOTO -> Column(Modifier.widthIn(min = 200.dp)) {
            TextMMD(stringResource(R.string.view_once_photo), style = KitType.Caption)
            InlineButton(stringResource(R.string.view_photo), onView, Modifier.padding(top = 6.dp).fillMaxWidth())
        }
        OnceUi.VIEWED -> TextMMD(stringResource(R.string.viewed), style = KitType.Body.copy(fontStyle = FontStyle.Italic))
        OnceUi.VIDEO -> TextMMD(stringResource(R.string.view_once_video), style = KitType.Body)
        OnceUi.OURS -> TextMMD(stringResource(R.string.view_once_photo), style = KitType.Body.copy(fontStyle = FontStyle.Italic))
    }
}

/** What a linked page says of itself, framed below the text; a tap opens the page. */
@Composable
internal fun LinkBox(link: PreviewUi, onOpen: () -> Unit) {
    Column(
        Modifier.padding(top = 8.dp).border(1.dp, Ink, RoundedCornerShape(8.dp)).tapped(onClick = onOpen).padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        if (link.title != null) TextMMD(link.title, style = KitType.Name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (link.about != null) TextMMD(link.about, style = KitType.BodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        TextMMD(link.site, Modifier.padding(top = 4.dp), style = KitType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A contact card: name and numbers, and what can be done with them, one button under the other. */
@Composable
internal fun Card(card: CardUi, onMessage: () -> Unit, onSave: () -> Unit) {
    Column(Modifier.widthIn(min = 200.dp)) {
        TextMMD(stringResource(R.string.contact), style = KitType.Caption)
        TextMMD(card.name, Modifier.padding(top = 4.dp), style = KitType.Name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        for (number in card.numbers) TextMMD(number, style = KitType.Body, maxLines = 1)
        if (card.known) InlineButton(stringResource(R.string.message), onMessage, Modifier.padding(top = 8.dp).fillMaxWidth())
        if (card.numbers.isNotEmpty()) InlineButton(stringResource(R.string.add_to_contacts), onSave, Modifier.padding(top = 8.dp).fillMaxWidth())
    }
}

/** A question with its options, each with a circle or a box and how many chose it. A tap on one votes. */
@Composable
internal fun PollBox(poll: PollUi, message: Long, on: ChatActions) {
    Column(Modifier.width(INSIDE)) {
        TextMMD(poll.question, style = KitType.Name)
        val kind = if (poll.ended) R.string.poll_final else if (poll.several) R.string.poll_several else R.string.poll_one
        TextMMD(stringResource(kind), Modifier.padding(top = 2.dp, bottom = 4.dp), style = KitType.Caption)
        poll.options.forEachIndexed { i, option ->
            Row(
                Modifier.fillMaxWidth().then(if (poll.ended) Modifier else Modifier.tapped { on.vote(message, i) }).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(36.dp)) { Mark(poll.several, option.mine) }
                TextMMD(option.text, Modifier.weight(1f), style = KitType.Body)
                if (option.votes > 0) TextMMD(option.votes.toString(), Modifier.padding(start = 8.dp), style = KitType.Label)
            }
        }
        InlineButton(stringResource(if (poll.ended) R.string.poll_results else R.string.poll_votes), { on.votes(message) }, Modifier.padding(top = 6.dp).fillMaxWidth())
    }
}

@Composable
private fun Mark(several: Boolean, chosen: Boolean) = if (several) CheckMark(chosen) else RadioMark(chosen)
