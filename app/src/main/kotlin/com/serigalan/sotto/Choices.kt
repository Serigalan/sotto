// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import com.serigalan.kompakt.kit.VolumeKeys
import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.NotifyUi
import com.serigalan.sotto.ui.Pattern
import com.serigalan.sotto.ui.Shown
import com.serigalan.sotto.ui.SoundUi
import com.serigalan.sotto.ui.Strength

/** What the user chose for this phone, with what holds until then. */
data class Choices(
    val large: Boolean = false,
    val enterSends: Boolean = false,
    val keys: VolumeKeys = VolumeKeys.DOWN_FORWARD,
    val unreadButton: Boolean = false,
    val unreadBefore: Boolean = true,
    /** How fast voice notes are played. */
    val speed: Float = 1f,
    val readReceipts: Boolean = true,
    val typing: Boolean = true,
    val blockUnknown: Boolean = false,
    val alerts: Map<NotifyKind, NotifyUi> = NotifyKind.entries.associateWith { NotifyUi(shown = if (it.call) Shown.NAME else Shown.NAME_AND_TEXT) },
) {
    fun alert(kind: NotifyKind): NotifyUi = alerts.getValue(kind)

    companion object {
        val LARGE = Key.flag("choice.large")
        val ENTER_SENDS = Key.flag("choice.enter.sends")
        val KEYS = Key("choice.volume.keys", VolumeKeys::valueOf, VolumeKeys::name)
        val UNREAD_BUTTON = Key.flag("choice.unread.button")
        val UNREAD_BEFORE = Key.flag("choice.unread.before")
        val SPEED = Key("choice.voice.speed", String::toFloat, Float::toString)

        fun of(db: SottoDb): Choices {
            val none = Choices()
            return Choices(
                large = db[LARGE] ?: none.large,
                enterSends = db[ENTER_SENDS] ?: none.enterSends,
                keys = db[KEYS] ?: none.keys,
                unreadButton = db[UNREAD_BUTTON] ?: none.unreadButton,
                unreadBefore = db[UNREAD_BEFORE] ?: none.unreadBefore,
                speed = db[SPEED] ?: none.speed,
                readReceipts = db[Choice.READ_RECEIPTS] ?: none.readReceipts,
                typing = db[Choice.TYPING] ?: none.typing,
                blockUnknown = db[Choice.BLOCK_UNKNOWN] ?: none.blockUnknown,
                alerts = none.alerts.mapValues { (kind, its) -> AlertKeys(kind).read(db, its) },
            )
        }
    }
}

/** Where the settings of one kind of notifications are kept. */
class AlertKeys(kind: NotifyKind) {
    private val family = "choice.alert.${kind.name.lowercase()}"
    private val on = Key.flag("$family.on")
    private val silent = Key.flag("$family.silent")
    private val uri = Key.text("$family.sound")
    private val title = Key.text("$family.sound.title")
    private val strength = Key("$family.strength", Strength::valueOf, Strength::name)
    private val pattern = Key("$family.pattern", Pattern::valueOf, Pattern::name)
    private val shown = Key("$family.shown", Shown::valueOf, Shown::name)

    fun read(db: SottoDb, none: NotifyUi) = NotifyUi(
        on = db[on] ?: none.on,
        sound = SoundUi(db[title].orEmpty(), db[uri], db[silent] ?: false),
        strength = db[strength] ?: none.strength,
        pattern = db[pattern] ?: none.pattern,
        shown = db[shown] ?: none.shown,
    )

    fun write(db: SottoDb, its: NotifyUi) {
        db[on] = its.on
        db[silent] = its.sound.silent
        db[uri] = its.sound.uri
        db[title] = its.sound.title.ifEmpty { null }
        db[strength] = its.strength
        db[pattern] = its.pattern
        db[shown] = its.shown
    }
}
