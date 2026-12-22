// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.serigalan.sotto.ui.R as Texts

/** The kinds of notifications, as Android's settings show them. */
object Channels {
    const val CONNECTION = "connection"
    const val PRIVATE = "private"
    const val GROUPS = "groups"

    /** Also gives them their names in the language of the phone, which may have changed. */
    fun create(context: Context) {
        fun channel(id: String, name: Int, importance: Int) = NotificationChannel(id, context.getString(name), importance)
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                channel(CONNECTION, Texts.string.connection, NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
                channel(PRIVATE, Texts.string.private_messages, NotificationManager.IMPORTANCE_HIGH),
                channel(GROUPS, Texts.string.group_messages, NotificationManager.IMPORTANCE_HIGH),
            ),
        )
    }
}
