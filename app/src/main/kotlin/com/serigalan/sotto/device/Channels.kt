// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.R as Texts
import com.serigalan.sotto.ui.SoundUi

/** The kinds of notifications, as Android's settings show them. */
object Channels {
    const val CONNECTION = "connection"
    private const val CALLS = "calls"

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    /** The notification of the connection itself. Also gives it its name anew in the language of the phone. */
    fun create(context: Context) = manager(context).createNotificationChannel(
        NotificationChannel(CONNECTION, context.getString(Texts.string.connection), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
    )

    /** For calls that ring; the ringing itself comes from [Alerts]. */
    fun forCalls(context: Context): String {
        manager(context).createNotificationChannel(
            NotificationChannel(CALLS, context.getString(Texts.string.private_calls), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
        return CALLS
    }

    /**
     * The channel for messages of a kind with a sound. Android never changes the sound of a channel, so another sound
     * is another channel, and the one before is removed.
     */
    fun forMessages(context: Context, kind: NotifyKind, sound: SoundUi): String {
        val manager = manager(context)
        val family = kind.name.lowercase() + "."
        val uri = Alerts.uri(kind, sound)
        val id = family + Integer.toHexString((uri?.toString() ?: "silent").hashCode())
        for (channel in manager.notificationChannels) if (channel.id.startsWith(family) && channel.id != id) manager.deleteNotificationChannel(channel.id)
        manager.createNotificationChannel(
            NotificationChannel(id, context.getString(kind.label), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(uri, Alerts.attributes(AudioAttributes.USAGE_NOTIFICATION))
                // Vibration has a strength in Sotto, which a channel does not know.
                enableVibration(false)
            },
        )
        return id
    }
}
