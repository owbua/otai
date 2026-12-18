package io.github.owbua.otai.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import io.github.owbua.otai.OtaiApplication
import io.github.owbua.otai.ui.cook.CookTimer
import io.github.owbua.otai.ui.cook.CookTimers
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json

/** Der Alarm enthält keine Rezeptdaten. Auch bei verspäteter Zustellung zählt nur der aktuelle Plan. */
class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as OtaiApplication).cookTimers.refresh()
    }
}

class TimerAlarms(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val prefs = context.getSharedPreferences("koch-timer", Context.MODE_PRIVATE)
    private val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
    private val alerts by lazy { TimerAlerts(context) }
    private val intent = Intent(context, TimerReceiver::class.java)

    fun createTimers(scope: CoroutineScope): CookTimers {
        val saved = prefs.getString("timers", null)
        val restored = if (saved != null && prefs.getInt("boot", -1) == bootCount) {
            runCatching { Json.decodeFromString<List<CookTimer>>(saved) }.getOrDefault(emptyList())
        } else emptyList()
        return CookTimers(
            scope,
            restored = restored,
            save = { active ->
                prefs.edit().putInt("boot", bootCount).putString("timers", Json.encodeToString(active)).apply()
            },
            schedule = ::schedule,
            notify = { alerts.timerFinished(it.title, it.label, "${it.recipeId}:${it.step}") },
        )
    }

    fun canScheduleExact() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    private fun schedule(deadline: Long?) {
        if (deadline == null) {
            val existing = PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
            ) ?: return
            alarms.cancel(existing)
            existing.cancel()
            return
        }
        val operation = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        if (canScheduleExact()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, operation)
                return
            } catch (_: SecurityException) {
                // Zugriff wurde zwischen Prüfung und Planung entzogen.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, operation)
    }
}
