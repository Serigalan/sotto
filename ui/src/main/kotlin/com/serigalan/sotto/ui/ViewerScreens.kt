// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.Rule
import java.io.Closeable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A photo as large as the display allows. A tap comes closer to where it was tapped, and the next one goes back. The
 * page keys and swipes turn to the photos before and after it.
 */
@Composable
fun PhotoScreen(photo: PhotoUi, title: String, subtitle: String, onBack: () -> Unit, onSave: (() -> Unit)?, onTurn: (forward: Boolean) -> Unit) {
    val actions = if (onSave == null) emptyList() else listOf(HeaderAction(Glyphs.Download, stringResource(R.string.save), onClick = onSave))
    var near by remember(photo.id) { mutableStateOf<Offset?>(null) }
    Screen(title, onBack, subtitle, actions) {
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().turnedBy { onTurn(it) }, contentAlignment = Alignment.Center) {
            val wide = constraints.maxWidth
            val high = constraints.maxHeight
            // Twice as large as it is shown at first, so that coming closer shows more and not only larger.
            val picture by LocalPictures.current.of(photo.id, wide * 2)
            picture?.let { image ->
                Image(
                    image, stringResource(R.string.photo),
                    Modifier.fillMaxSize()
                        .pointerInput(photo.id) { detectTapGestures { at -> near = if (near == null) Offset(at.x / wide, at.y / high) else null } }
                        .graphicsLayer {
                            val at = near
                            if (at != null) {
                                scaleX = CLOSER
                                scaleY = CLOSER
                                transformOrigin = TransformOrigin(at.x, at.y)
                            }
                        },
                    contentScale = ContentScale.Fit,
                )
            }
        }
    }
}

private const val CLOSER = 2.5f

/** The pages of a PDF, drawn by Android's own renderer. It has one page open at a time and is not safe across threads. */
class PdfPages private constructor(private val file: ParcelFileDescriptor, private val renderer: PdfRenderer) : Closeable {
    /** Width over height of every page, read once so that the list keeps its layout while it is turned. */
    val ratios: List<Float> = List(renderer.pageCount) { i ->
        renderer.openPage(i).use { if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else 1f }
    }
    private var closed = false

    /** One page as a picture [width] pixels wide, on white, or null once closed. */
    fun render(index: Int, width: Int): ImageBitmap? = synchronized(this) {
        if (closed) return null
        renderer.openPage(index).use { page ->
            val height = (width / ratios[index]).toInt().coerceIn(1, width * 4)
            val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            picture.eraseColor(android.graphics.Color.WHITE)
            page.render(picture, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            picture.asImageBitmap()
        }
    }

    override fun close() = synchronized(this) {
        if (!closed) {
            closed = true
            renderer.close()
            file.close()
        }
    }

    companion object {
        /** Null for anything the renderer cannot show, such as a PDF with a password. It closes [file] in the end. */
        fun open(file: ParcelFileDescriptor): PdfPages? {
            var renderer: PdfRenderer? = null
            return try {
                renderer = PdfRenderer(file)
                PdfPages(file, renderer).also { check(it.ratios.isNotEmpty()) }
            } catch (_: Exception) {
                runCatching { renderer?.close() }
                runCatching { file.close() }
                null
            }
        }
    }
}

/** A PDF like pictures: page under page at the width of the display, and the number of the one in view below the title. */
@Composable
fun PdfScreen(title: String, pages: PdfPages, onBack: () -> Unit, onMore: () -> Unit) {
    val list = rememberLazyListState()
    val current by remember {
        derivedStateOf {
            // The page that fills most of the screen.
            val info = list.layoutInfo
            info.visibleItemsInfo.maxByOrNull { minOf(it.offset + it.size, info.viewportEndOffset) - maxOf(it.offset, info.viewportStartOffset) }?.index ?: 0
        }
    }
    // A page at a time: one that is taller than the screen is first shown to its end.
    val overlap = with(LocalDensity.current) { OVERLAP.toPx() }
    val turn: suspend (Boolean) -> Unit = turn@{ forward ->
        val info = list.layoutInfo
        val start = info.viewportStartOffset
        val end = info.viewportEndOffset
        val shown = info.visibleItemsInfo.firstOrNull { it.index == current } ?: return@turn
        val step = (end - start - overlap).coerceAtLeast((end - start) / 2f)
        val hidden = if (forward) shown.offset + shown.size - end else start - shown.offset
        when {
            hidden > 1 -> list.scrollBy(minOf(step, hidden.toFloat()) * if (forward) 1 else -1)
            forward && current + 1 < info.totalItemsCount -> list.scrollToItem(current + 1)
            !forward && current > 0 -> list.scrollToItem(current - 1)
        }
    }
    val more = HeaderAction(Glyphs.More, stringResource(R.string.details), onClick = onMore)
    Screen(title, onBack, stringResource(R.string.page_of, current + 1, pages.ratios.size), listOf(more)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = constraints.maxWidth
            // Room below the last page, so that it can start at the top as the others do.
            LazyColumn(Modifier.fillMaxSize().turnedBy(turn), list, PaddingValues(bottom = maxHeight), userScrollEnabled = false) {
                items(pages.ratios.size) { i ->
                    val picture by produceState<ImageBitmap?>(null, pages, i, width) { value = withContext(Dispatchers.IO) { pages.render(i, width) } }
                    Box(Modifier.fillMaxWidth().aspectRatio(pages.ratios[i].coerceAtLeast(0.25f))) {
                        picture?.let { Image(it, stringResource(R.string.page_of, i + 1, pages.ratios.size), Modifier.fillMaxSize()) }
                    }
                    if (i < pages.ratios.lastIndex) Rule()
                }
            }
        }
    }
}
