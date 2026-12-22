// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import com.serigalan.kompakt.kit.VolumeKeys
import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.get
import com.serigalan.sotto.store.SottoDb

/** What the user chose for this phone, with what holds until then. */
data class Choices(
    val large: Boolean = false,
    val enterSends: Boolean = false,
    val keys: VolumeKeys = VolumeKeys.DOWN_FORWARD,
    val unreadButton: Boolean = false,
    val unreadBefore: Boolean = true,
    val readReceipts: Boolean = true,
    val typing: Boolean = true,
    val blockUnknown: Boolean = false,
) {
    companion object {
        val LARGE = Key.flag("choice.large")
        val ENTER_SENDS = Key.flag("choice.enter.sends")
        val KEYS = Key("choice.volume.keys", VolumeKeys::valueOf, VolumeKeys::name)
        val UNREAD_BUTTON = Key.flag("choice.unread.button")
        val UNREAD_BEFORE = Key.flag("choice.unread.before")

        fun of(db: SottoDb): Choices {
            val none = Choices()
            return Choices(
                large = db[LARGE] ?: none.large,
                enterSends = db[ENTER_SENDS] ?: none.enterSends,
                keys = db[KEYS] ?: none.keys,
                unreadButton = db[UNREAD_BUTTON] ?: none.unreadButton,
                unreadBefore = db[UNREAD_BEFORE] ?: none.unreadBefore,
                readReceipts = db[Choice.READ_RECEIPTS] ?: none.readReceipts,
                typing = db[Choice.TYPING] ?: none.typing,
                blockUnknown = db[Choice.BLOCK_UNKNOWN] ?: none.blockUnknown,
            )
        }
    }
}
