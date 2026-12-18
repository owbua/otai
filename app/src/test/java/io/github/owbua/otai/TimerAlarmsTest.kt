package io.github.owbua.otai

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.owbua.otai.util.TimerAlarms
import io.github.owbua.otai.util.TimerReceiver
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class TimerAlarmsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OtaiApplication>()
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Test fun alarmSurvivesProcessRecreationAndNotifiesOnlyOnce() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val oldScope = MainScope()
        val timers = TimerAlarms(app).createTimers(oldScope)
        val start = SystemClock.elapsedRealtime()
        timers.toggle(TestData.hackPilz, 0)
        timers.toggle(TestData.hackPilz, 2)
        assertEquals(start + 180_000, alarms.single().triggerAtMs)
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarms.single().getType())
        assertEquals(0L, alarms.single().windowLengthMs)
        oldScope.cancel()

        // Der Empfänger verwendet die frisch aus dem Speicher erzeugte Instanz der Application.
        ShadowSystemClock.advanceBy(Duration.ofMinutes(3))
        val receiver = TimerReceiver()
        receiver.onReceive(app, Intent())
        assertEquals(start + 1_200_000, alarms.single().triggerAtMs)
        val manager = app.getSystemService(NotificationManager::class.java)
        assertEquals(1, manager.activeNotifications.size)
        manager.cancelAll()
        receiver.onReceive(app, Intent())
        assertEquals(0, manager.activeNotifications.size)
        app.cookTimers.reset(TestData.hackPilz.id, 0)
        assertTrue(alarms.isEmpty())
    }

    @Test fun fallbackAndPauseResume() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val timers = app.cookTimers
        timers.toggle(TestData.hackPilz, 2)
        assertTrue(alarms.single().isAllowWhileIdle)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        timers.toggle(TestData.hackPilz, 2)
        assertTrue(alarms.isEmpty())
        val scope = MainScope()
        val restored = TimerAlarms(app).createTimers(scope)
        assertEquals(150_000L, restored.state.value.single().state.remainingMs)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(45))
        restored.toggle(TestData.hackPilz, 2)
        assertEquals(SystemClock.elapsedRealtime() + 150_000, alarms.single().triggerAtMs)
        restored.reset(TestData.hackPilz.id, 2)
        assertTrue(alarms.isEmpty())
        scope.cancel()
    }
}
