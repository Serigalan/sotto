// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.graphics.ImageDecoder
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.store.Attachment
import com.serigalan.sotto.store.Store
import com.serigalan.sotto.ui.Pictures
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The pictures of messages, decrypted and as large as they are shown. The latest are kept in memory, none on the disk. */
class PictureShelf(private val store: Store, private val media: MediaFiles) : Pictures {
    private data class Key(val file: Long, val width: Int)

    private val shelf = object : LruCache<Key, ImageBitmap>(32 * 1024) {
        override fun sizeOf(key: Key, value: ImageBitmap): Int = value.width * value.height * 4 / 1024
    }

    @Composable
    override fun of(file: Long, width: Int): State<ImageBitmap?> {
        val key = Key(file, width)
        return produceState(shelf[key], key) { value = load(file, width) }
    }

    /** Null when it is not here, or no picture. */
    suspend fun load(file: Long, width: Int): ImageBitmap? {
        val key = Key(file, width)
        shelf[key]?.let { return it }
        val row = store.read { attachmentQueries.byId(file).executeAsOneOrNull() } ?: return null
        return withContext(Dispatchers.IO) {
            try {
                decode(media.bytes(row) ?: return@withContext null, width).also { shelf.put(key, it) }
            } catch (e: IOException) {
                Log.w("Pictures", "cannot show a picture", e)
                null
            }
        }
    }

    companion object {
        /** Decodes a picture so that its shorter side has [width] pixels, but never larger than it is. */
        @Throws(IOException::class)
        fun decode(bytes: ByteArray, width: Int): ImageBitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val scale = (width.toFloat() / minOf(info.size.width, info.size.height)).coerceAtMost(1f)
            decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.asImageBitmap()
    }
}

/** What is in a file of a message; null when it is not on the phone. */
fun MediaFiles.bytes(row: Attachment): ByteArray? {
    val name = row.file_ ?: return null
    return open(name, row.file_key ?: return null, row.size).use { it.readBytes() }
}
