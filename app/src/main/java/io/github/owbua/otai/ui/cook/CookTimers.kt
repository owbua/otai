package io.github.owbua.otai.ui.cook

import android.os.SystemClock
import io.github.owbua.otai.data.model.Recipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Zeitpunkte beziehen sich auf elapsedRealtime und gelten nur bis zum nächsten Gerätestart. */
@Serializable
data class StepTimerState(val totalMs: Long, val remainingMs: Long, val endAt: Long? = null) {
    val running get() = endAt != null
    fun remainingAt(now: Long) = if (endAt != null) (endAt - now).coerceAtLeast(0) else remainingMs
}

@Serializable
data class CookTimer(
    val recipeId: String,
    val step: Int,
    val title: String,
    val label: String,
    val state: StepTimerState,
) {
    val finished get() = !state.running && state.remainingMs == 0L
}

/**
 * Pro App ein Zeitplan. Bedienung, Android-Alarm und Coroutine laufen auf dem Main-Thread.
 * Nur der nächste Ablauf braucht einen Wecker. Nach jedem Ereignis wird neu geplant.
 */
class CookTimers(
    private val scope: CoroutineScope,
    val clock: () -> Long = { SystemClock.elapsedRealtime() },
    restored: List<CookTimer> = emptyList(),
    private val save: (List<CookTimer>) -> Unit = {},
    private val schedule: (Long?) -> Unit = {},
    private val notify: (CookTimer) -> Unit,
) {
    private val timers = MutableStateFlow(restored)
    val state = timers.asStateFlow()
    private var wakeup: Job? = null

    fun toggle(recipe: Recipe, step: Int) {
        val def = recipe.steps.getOrNull(step)?.timer ?: return
        val now = clock()
        val previous = timers.value.find { it.recipeId == recipe.id && it.step == step }
        if (previous?.state?.running == true && previous.state.remainingAt(now) == 0L) {
            refresh()
            return
        }
        val total = def.seconds * 1000L
        val next = when {
            previous == null || previous.finished -> StepTimerState(total, total, now + total)
            previous.state.running -> previous.state.copy(remainingMs = previous.state.remainingAt(now), endAt = null)
            else -> previous.state.copy(endAt = now + previous.state.remainingMs)
        }
        val timer = CookTimer(recipe.id, step, recipe.title, def.label ?: "Schritt ${step + 1}", next)
        update(timers.value.filterNot { it == previous } + timer)
    }

    fun reset(recipeId: String, step: Int) {
        update(timers.value.map {
            if (it.recipeId == recipeId && it.step == step) {
                it.copy(state = StepTimerState(it.state.totalMs, it.state.totalMs))
            } else it
        })
    }

    fun clearInactive(recipeId: String) {
        timers.value = timers.value.filterNot {
            it.recipeId == recipeId && !it.state.running && (it.finished || it.state.remainingMs == it.state.totalMs)
        }
    }

    /** Auch nach Prozessneustart oder Rückkehr aus den Android-Einstellungen. */
    fun refresh() = update(timers.value)

    private fun update(entries: List<CookTimer>) {
        val now = clock()
        val due = entries.filter { it.state.running && it.state.remainingAt(now) == 0L }
        val next = entries.map {
            if (it in due) it.copy(state = it.state.copy(remainingMs = 0, endAt = null)) else it
        }
        // Abgelaufene und zurückgesetzte Timer müssen nur noch in der aktuellen Ansicht erscheinen.
        if (timers.value != next) {
            timers.value = next
            save(next.filter { it.state.running || it.state.remainingMs in 1 until it.state.totalMs })
        }
        wakeup?.cancel()
        val deadline = next.mapNotNull { it.state.endAt }.minOrNull()
        schedule(deadline)
        if (deadline != null) {
            wakeup = scope.launch {
                delay((deadline - clock()).coerceAtLeast(1))
                refresh()
            }
        }
        due.forEach(notify)
    }
}
