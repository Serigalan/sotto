// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import com.google.zxing.qrcode.encoder.QRCode
import com.serigalan.kompakt.kit.Ink
import kotlin.math.floor

/**
 * [content] as a QR code, in whole pixels, so that e-ink shows its edges sharp. With [bytes] each letter stands for one
 * byte, in the order of ISO 8859-1, and not for a letter.
 */
@Composable
fun QrCode(content: String, description: String, modifier: Modifier = Modifier, bytes: Boolean = false) {
    val code = remember(content) { encode(content, if (bytes) "ISO-8859-1" else "UTF-8") }
    Canvas(modifier.aspectRatio(1f).semantics { contentDescription = description }) {
        val side = code.matrix.width
        val pixel = floor(size.minDimension / side).coerceAtLeast(1f)
        val start = floor((size.minDimension - pixel * side) / 2)
        for (y in 0 until side) {
            var x = 0
            while (x < side) {
                if (code.matrix.get(x, y).toInt() == 0) {
                    x++
                    continue
                }
                // Neighbours are drawn as one, so that no gap shows between them.
                val first = x
                while (x < side && code.matrix.get(x, y).toInt() == 1) x++
                drawRect(Ink, Offset(start + first * pixel, start + y * pixel), Size((x - first) * pixel, pixel))
            }
        }
    }
}

private fun encode(content: String, signs: String): QRCode = Encoder.encode(content, ErrorCorrectionLevel.L, mapOf(EncodeHintType.CHARACTER_SET to signs))
