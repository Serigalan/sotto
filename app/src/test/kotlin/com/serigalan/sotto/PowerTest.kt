// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.app.AlarmManager
import android.app.Application
import com.serigalan.sotto.device.AndroidPower
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSystemClock

/** What wakes a phone that sleeps. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PowerTest {
    @Test fun anAlarmIsSetWithAndWithoutTheRightToExactOnes() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val power = AndroidPower(app, inView = MutableStateFlow(false))
        for (allowed in listOf(true, false)) {
            ShadowAlarmManager.setCanScheduleExactAlarms(allowed)
            val sleep = launch(start = CoroutineStart.UNDISPATCHED) { power.sleep(60_000) }
            val alarm = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single()
            assertTrue(alarm.isAllowWhileIdle)
            assertEquals(allowed, alarm.windowLengthMs == ShadowAlarmManager.WINDOW_EXACT)
            ShadowSystemClock.advanceBy(61, TimeUnit.SECONDS)
            power.rang()
            withTimeout(5_000) { sleep.join() }
        }
    }
}
