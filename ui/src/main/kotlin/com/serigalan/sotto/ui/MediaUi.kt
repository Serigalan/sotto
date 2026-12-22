// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap

/** Whether a file is on the phone. */
enum class Presence { OFFERED, LOADING, HERE, GONE }

@Immutable
data class PhotoUi(val id: Long, val width: Int, val height: Int, val presence: Presence, /** Such as "1.2 MB". */ val size: String)

/** A file with its name, or its kind if it has none. */
@Immutable
data class FileUi(val id: Long, val name: String, /** Such as "PDF · 1.2 MB". */ val detail: String, val presence: Presence)

@Immutable
data class VoiceUi(val id: Long, val length: String, val presence: Presence)

/** The voice note that is playing now. */
@Immutable
data class PlayingUi(val id: Long, val at: String, val length: String, val part: Float, /** Such as "1.5×". */ val speed: String)

/** A photo that can be seen once: before, after, or something of the kind that Sotto cannot show. */
enum class OnceUi { PHOTO, VIEWED, VIDEO, OURS }

@Immutable
data class PollUi(
    val question: String,
    val options: List<Option>,
    val several: Boolean,
    val ended: Boolean,
    val votes: Int,
) {
    @Immutable
    data class Option(val text: String, val votes: Int, val mine: Boolean)
}

/** The page a link leads to: its title and description, and the site it is on. */
@Immutable
data class PreviewUi(val url: String, val title: String?, val about: String?, val site: String)

/** A contact card; [known] when someone with one of its numbers can be written to. */
@Immutable
data class CardUi(val name: String, val numbers: List<String>, val known: Boolean)

/** Gives the pictures of messages. The app decrypts and keeps them, the screens only ask. */
interface Pictures {
    /** A picture about as wide as [width] pixels. It is there at once if it was asked for before; otherwise it comes later. */
    @Composable fun of(file: Long, width: Int): State<ImageBitmap?>
}

val LocalPictures = staticCompositionLocalOf<Pictures> {
    object : Pictures {
        private val none = mutableStateOf<ImageBitmap?>(null)

        @Composable override fun of(file: Long, width: Int): State<ImageBitmap?> = none
    }
}
