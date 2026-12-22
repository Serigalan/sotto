// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.serigalan.sotto.App
import com.serigalan.sotto.MainActivity
import com.serigalan.sotto.R
import com.serigalan.sotto.ui.R as Texts

/** The app this context belongs to. */
val Context.app: App get() = applicationContext as App

/**
 * Keeps the app alive while the phone is linked: the Kompakt has no push service that could start it when a message
 * comes. All the work is done elsewhere; Android only wants to see a service and its notification.
 */
class ConnectionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            startForeground(NOTIFICATION, notification())
            START_STICKY
        } catch (_: IllegalStateException) {
            // Android lets nobody into the foreground just now. The next alarm of the connection tries again.
            stopSelf()
            START_NOT_STICKY
        }
    }

    private fun notification(): Notification = Notification.Builder(this, Channels.CONNECTION)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(Texts.string.stays_connected))
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setShowWhen(false).setOngoing(true)
        .build()

    companion object {
        private const val NOTIFICATION = 1

        fun start(context: Context) = try {
            context.startForegroundService(Intent(context, ConnectionService::class.java))
        } catch (_: IllegalStateException) {
            // Not allowed from the background. It is tried again whenever the app is woken or opened.
            null
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConnectionService::class.java))
        }
    }
}

/** After the phone was started or Sotto was updated, the connection comes back by itself. */
class Started : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Creating the app does all that is needed; nothing else is taken from the intent.
        context.app.power.moment()
    }
}
