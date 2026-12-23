// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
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
        fun decode(bytes: ByteArray, width: Int): ImageBitmap = decoded(bytes) { wide, high -> width.toFloat() / minOf(wide, high) }.asImageBitmap()
    }
}

/** A picture the right way up, made smaller by what [scale] makes of its width and height; it never gets larger. */
@Throws(IOException::class)
private fun decoded(bytes: ByteArray, scale: (Int, Int) -> Float): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
    val size = info.size
    val by = scale(size.width, size.height).coerceAtMost(1f)
    decoder.setTargetSize((size.width * by).roundToInt().coerceAtLeast(1), (size.height * by).roundToInt().coerceAtLeast(1))
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
}

/** Reads a picture from anywhere on the phone, with its longer side cut down to [longest]. */
@Throws(IOException::class)
internal fun Context.picture(uri: Uri, longest: Int): Bitmap {
    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("cannot read")
    return decoded(bytes) { wide, high -> longest.toFloat() / maxOf(wide, high) }
}

/** What is in a file of a message; null when it is not on the phone. */
fun MediaFiles.bytes(row: Attachment): ByteArray? {
    val name = row.file_ ?: return null
    return open(name, row.file_key ?: return null, row.size).use { it.readBytes() }
}
