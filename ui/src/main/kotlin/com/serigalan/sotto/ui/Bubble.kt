// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.Rule
import com.serigalan.kompakt.kit.SecondaryButton

/** 15 sp, bold: names above messages, days, and what else has to be found quickly between them. */
internal val SmallBold = KitType.Caption.copy(fontWeight = FontWeight.Bold)

/** The text of messages: 21 sp, or 25 sp for whoever wants it larger. */
internal fun messageStyle(large: Boolean): TextStyle = if (large) KitType.Body.copy(fontSize = 25.sp, lineHeight = 30.sp) else KitType.Body

/** The room messages have; the rest of the width tells which side they are on. */
internal val WIDEST = 266.dp

/** Something to do with a message, inside of it and as wide as it is. */
@Composable
internal fun InlineButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) =
    SecondaryButton(label, onClick, modifier, ButtonSize.MEDIUM, icon)

/**
 * A message: what others wrote on the left in a thin frame, what we wrote on the right in a thicker one that has a
 * corner at its foot. A long press opens what can be done with it.
 */
@Composable
internal fun Bubble(message: MessageUi, large: Boolean, playing: PlayingUi?, on: ChatActions) {
    val mine = message.mine
    Column(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 16.dp),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
    ) {
        if (message.author != null) {
            TextMMD(message.author, Modifier.padding(start = 4.dp, bottom = 6.dp), style = SmallBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val shape = if (mine) RoundedCornerShape(12.dp, 12.dp, 0.dp, 12.dp) else RoundedCornerShape(12.dp)
        Column(
            Modifier
                .widthIn(max = WIDEST)
                .border(if (mine) 2.dp else 1.dp, Ink, shape)
                .longPress { on.message(message.id) }
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            message.quote?.let { Quote(it, Modifier.padding(bottom = 6.dp)) { on.quoted(message.id) } }
            if (message.photos.isNotEmpty()) Box(Modifier.padding(vertical = 3.dp)) { Photos(message.photos, on) }
            message.once?.let { Once(it) { on.once(message.id) } }
            message.voice?.let { VoiceLine(it, playing, on) }
            for (file in message.files) FileLine(file, on)
            message.poll?.let { PollBox(it, message.id, on) }
            message.cards.forEachIndexed { i, card -> Card(card, { on.write(message.id, i) }, { on.keep(message.id, i) }) }
            message.text?.let { MessageText(it, messageStyle(large), message.id, on::link) }
            message.link?.let { LinkBox(it) { on.link(it.url) } }
            message.place?.let { InlineButton(stringResource(R.string.show_on_map), { on.place(it) }, Modifier.padding(top = 8.dp).fillMaxWidth(), Glyphs.Place) }
            message.call?.let { InlineButton(stringResource(R.string.join), { on.link(it) }, Modifier.padding(top = 8.dp).fillMaxWidth(), Glyphs.Phone) }
            message.note?.let { TextMMD(it, style = messageStyle(large).copy(fontStyle = FontStyle.Italic)) }
            if (message.sent == SentUi.FAILED) {
                InlineButton(stringResource(R.string.send_again), { on.again(message.id) }, Modifier.padding(top = 8.dp).fillMaxWidth(), Glyphs.Send)
            }
        }
        if (message.reactions.isNotEmpty()) Reactions(message.reactions) { on.reactions(message.id) }
        Below(message)
    }
}

/** The message this one answers, with a line at its side; a tap goes there. */
@Composable
internal fun Quote(quote: QuoteUi, modifier: Modifier = Modifier, onClick: () -> Unit) {
    SetOff(modifier.clickable(interactionSource = null, indication = null, onClick = onClick)) {
        TextMMD(stringResource(R.string.quote_of, quote.author, quote.text), style = KitType.BodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Reactions(reactions: List<String>, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(top = 4.dp)
            .border(1.5.dp, Ink, RoundedCornerShape(14.dp))
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (reaction in reactions) TextMMD(reaction, style = KitType.BodySmall, maxLines = 1)
    }
}

/** When it was sent, and how far it got. */
@Composable
private fun Below(message: MessageUi) {
    Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (message.sent == SentUi.FAILED) {
            Icon(Glyphs.Warning, contentDescription = null, tint = Ink, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            TextMMD(stringResource(R.string.not_sent), style = SmallBold)
        } else {
            TextMMD(if (message.edited) stringResource(R.string.edited_at, message.time) else message.time, style = KitType.Caption)
            message.sent?.let { Ticks(it, Modifier.padding(start = 4.dp)) }
        }
    }
}

/** A day, or news of the chat, in the middle between the messages. */
@Composable
internal fun Between(text: String, bold: Boolean) {
    TextMMD(
        text, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 2.dp),
        style = if (bold) SmallBold else KitType.Caption.copy(lineHeight = 18.sp), textAlign = TextAlign.Center,
    )
}

/** The line above the first message that was not read yet. */
@Composable
internal fun NewLine() {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Rule(Modifier.weight(1f), thickness = 2.dp)
        TextMMD(stringResource(R.string.new_messages), Modifier.padding(horizontal = 10.dp), style = SmallBold)
        Rule(Modifier.weight(1f), thickness = 2.dp)
    }
}
