// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import com.serigalan.sotto.App
import com.serigalan.sotto.CallActivity
import com.serigalan.sotto.Parts
import com.serigalan.sotto.R
import com.serigalan.sotto.core.Call
import com.serigalan.sotto.core.CallStage
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.R as Texts
import com.serigalan.sotto.ui.Shown
import com.serigalan.sotto.words.nameOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Tells the phone and its owner of a call: rings, brings the call to the display, and gives the sound its way. */
class CallAlerts(private val app: App, private val parts: Parts) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private var ringing: Alerts.Playing? = null
    private val awake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sotto:call").apply { setReferenceCounted(false) }

    private fun kind(call: Call) = if (call.several) NotifyKind.GROUP_CALLS else NotifyKind.CALLS

    /** Whether a call that rings here is to be told of at all. */
    fun wanted(call: Call) = parts.choices.value.alert(kind(call)).on

    /** Follows the call there is, until it is cancelled. */
    suspend fun watch(): Nothing = parts.calling.call.collect { call ->
        val stage = call?.stage
        if (call != null && !call.over) awake.acquire(LONGEST) else if (awake.isHeld) awake.release()
        if (stage == CallStage.INCOMING) ring(call) else hush()
        // Sound is only taken from others once we speak or wait to.
        if (call == null || call.over || stage == CallStage.INCOMING) parts.sound.end() else parts.sound.begin()
        parts.sound.waitTone(stage == CallStage.RINGING)
    }

    private suspend fun ring(call: Call) {
        if (ringing != null || !wanted(call)) return
        val its = parts.choices.value.alert(kind(call))
        ringing = parts.notifier.alerts.ring(kind(call), its)
        val name = if (its.shown == Shown.NOTHING) app.words.text(Texts.string.incoming_call_somebody) else parts.store.read { nameOf(call.partner, app.words) }
        val open = CallActivity.open(app)
        val answer = PendingIntent.getActivity(app, 3, CallActivity.accept(app), PendingIntent.FLAG_IMMUTABLE)
        val style = Notification.CallStyle.forIncomingCall(Person.Builder().setName(name).setImportant(true).build(), decline(app), answer)
        manager.notify(
            RINGS,
            Notification.Builder(app, Channels.forCalls(app)).setSmallIcon(R.drawable.ic_notification).setStyle(style).setCategory(Notification.CATEGORY_CALL)
                .setContentText(app.words.text(Texts.string.incoming_call)).setContentIntent(PendingIntent.getActivity(app, 2, open, PendingIntent.FLAG_IMMUTABLE))
                .setFullScreenIntent(PendingIntent.getActivity(app, 2, open, PendingIntent.FLAG_IMMUTABLE), true).setOngoing(true).build(),
        )
        // The display shows this app already, where Android would only show the notification.
        if (app.inView.value) app.startActivity(open)
    }

    /** The ringing stops, but the call can still be answered. */
    fun silence() = ringing?.stop() ?: Unit

    private fun hush() {
        ringing?.stop()
        ringing = null
        manager.cancel(RINGS)
    }

    companion object {
        private const val RINGS = 2
        private const val LONGEST = 4 * 3_600_000L

        internal fun decline(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 4, Intent(context, CallEnder::class.java), PendingIntent.FLAG_IMMUTABLE)
    }
}

/** Keeps the microphone open while the call is not on the display. Android asks for a service with a notification for that. */
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = intent?.getStringExtra(NAME) ?: getString(Texts.string.ongoing_call)
        val notification = Notification.Builder(this, Channels.CONNECTION).setSmallIcon(R.drawable.ic_notification).setCategory(Notification.CATEGORY_CALL)
            .setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName(name).setImportant(true).build(), CallAlerts.decline(this)))
            .setContentIntent(PendingIntent.getActivity(this, 2, CallActivity.open(this), PendingIntent.FLAG_IMMUTABLE)).setOngoing(true).setShowWhen(false).build()
        try {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: IllegalStateException) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val NOTIFICATION = 3
        private const val NAME = "name"

        /** To be called while the call is on the display: only then Android lets the service hear anything. */
        fun start(context: Context, name: String) = try {
            context.startForegroundService(Intent(context, CallService::class.java).putExtra(NAME, name))
        } catch (_: IllegalStateException) {
            null
        }

        /** Runs as long as there is a call. */
        suspend fun follow(app: App, parts: Parts) {
            while (true) {
                parts.calling.call.map { it != null && !it.over && it.stage != CallStage.INCOMING }.first { it }
                parts.calling.call.first { it == null || it.over }
                app.stopService(Intent(app, CallService::class.java))
            }
        }
    }
}

/** Declines or ends the call from its notification. */
class CallEnder : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.app.opening.value as? App.Opening.Done)?.parts?.calling?.hangUp()
    }
}
