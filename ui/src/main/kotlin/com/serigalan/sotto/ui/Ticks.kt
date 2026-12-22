// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.Paper

/** One tick for sent, two for delivered, and two in white on black for read. Nothing while it waits. */
@Composable
internal fun Ticks(sent: SentUi, modifier: Modifier = Modifier) {
    val label = when (sent) {
        SentUi.WAITING, SentUi.FAILED -> return
        SentUi.SENT -> R.string.sent
        SentUi.DELIVERED -> R.string.delivered
        SentUi.READ -> R.string.read
    }
    val description = stringResource(label)
    val two = sent != SentUi.SENT
    val read = sent == SentUi.READ
    val width = if (read) 26.dp else if (two) 19.dp else 12.dp
    Canvas(modifier.size(width, 15.dp).semantics { contentDescription = description }) {
        if (read) drawRoundRect(Ink, cornerRadius = CornerRadius(5.dp.toPx()))
        val left = if (read) 4.dp.toPx() else 1.dp.toPx()
        tick(left, if (read) Paper else Ink)
        if (two) tick(left + 7.dp.toPx(), if (read) Paper else Ink)
    }
}

private fun DrawScope.tick(left: Float, color: Color) {
    val unit = 1.dp.toPx()
    val path = Path().apply {
        moveTo(left, 8f * unit)
        lineTo(left + 3f * unit, 11.5f * unit)
        lineTo(left + 10f * unit, 3.5f * unit)
    }
    drawPath(path, color, style = Stroke(1.75f * unit, cap = StrokeCap.Round))
}
