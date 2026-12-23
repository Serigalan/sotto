// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import com.serigalan.sotto.core.Power
import java.util.PriorityQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps the phone awake while there is something to do, and wakes it when the time has come. */
class AndroidPower(private val context: Context, private val inView: StateFlow<Boolean>) : Power {
    private val manager = context.getSystemService(PowerManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val work = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sotto:work")
    private val moment = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sotto:moment").apply { setReferenceCounted(false) }

    override val inUse: Boolean get() = inView.value

    override fun moment() = moment.acquire(MOMENT)

    override suspend fun <T> awake(block: suspend () -> T): T {
        // Counted, and never for good: whatever goes wrong, the battery is not emptied by it.
        work.acquire(LONGEST)
        try {
            return block()
        } finally {
            synchronized(work) { if (work.isHeld) work.release() }
        }
    }

    override suspend fun sleep(millis: Long) {
        val until = SystemClock.elapsedRealtime() + millis
        // While someone looks at the app the phone does not sleep, and waiting needs no alarm. Once they no longer do,
        // the rest of the time is waited for with one: a phone that sleeps does not count the seconds.
        if (inUse) withTimeoutOrNull(millis) { inView.first { !it } } ?: return
        if (until <= SystemClock.elapsedRealtime()) return
        val sleeper = Sleeper(until)
        add(sleeper)
        try {
            sleeper.over.await()
        } finally {
            remove(sleeper)
        }
    }

    private class Sleeper(val until: Long) : Comparable<Sleeper> {
        val over = CompletableDeferred<Unit>()
        override fun compareTo(other: Sleeper) = until.compareTo(other.until)
    }

    private val sleepers = PriorityQueue<Sleeper>()
    private var alarmAt = 0L

    private fun add(sleeper: Sleeper) = synchronized(sleepers) {
        sleepers.add(sleeper)
        setAlarm()
    }

    private fun remove(sleeper: Sleeper) = synchronized(sleepers) {
        if (sleepers.remove(sleeper)) setAlarm()
    }

    /** One alarm for whoever is first. */
    private fun setAlarm() {
        val next = sleepers.peek()?.until
        if (next == null) {
            if (alarmAt != 0L) alarms.cancel(intent())
            alarmAt = 0
        } else if (next != alarmAt) {
            alarmAt = next
            // The right to exact alarms can be taken back in Android's settings; then they are a few minutes late.
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, next, intent())
            else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, next, intent())
        }
    }

    private fun intent() = PendingIntent.getBroadcast(context, 0, Intent(context, Wakeup::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The alarm went off: whoever waited goes on, and the phone stays awake for them to begin. */
    fun rang() {
        moment()
        val due = synchronized(sleepers) {
            alarmAt = 0
            val now = SystemClock.elapsedRealtime()
            generateSequence { sleepers.peek()?.takeIf { it.until <= now }?.let { sleepers.poll() } }.toList().also { setAlarm() }
        }
        for (sleeper in due) sleeper.over.complete(Unit)
    }

    /** Whether the phone lets Sotto work and use the network while it sleeps. */
    val free: Boolean get() = manager.isIgnoringBatteryOptimizations(context.packageName)

    private companion object {
        const val MOMENT = 10_000L
        const val LONGEST = 10 * 60_000L
    }
}

/** Where the alarm of [AndroidPower] arrives, also when the app has to be started for it. */
class Wakeup : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = context.app.power.rang()
}
