package io.github.owbua.otai

import android.app.Application
import io.github.owbua.otai.data.KitchenRepository
import io.github.owbua.otai.data.RecipeRepository
import io.github.owbua.otai.data.RecipeStore
import io.github.owbua.otai.util.TimerAlarms
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class OtaiApplication : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val repository by lazy { RecipeRepository(RecipeStore(filesDir), appScope, Dispatchers.IO) }
    val kitchen by lazy { KitchenRepository(filesDir, appScope, Dispatchers.IO) }
    val timerAlarms by lazy { TimerAlarms(this) }
    val cookTimers by lazy { timerAlarms.createTimers(appScope) }
    val settings by lazy { io.github.owbua.otai.data.SettingsRepository(this) }
}
