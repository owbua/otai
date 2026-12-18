package io.github.owbua.otai.ui.cook

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.owbua.otai.data.RecipeRepository
import io.github.owbua.otai.data.model.Recipe
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class CookUiState(
    val recipe: Recipe? = null,
    val servings: Int = 2,
    val step: Int = 0,
    val timers: Map<Int, StepTimerState> = emptyMap(),
    val now: Long = 0,
)

class CookViewModel(
    repo: RecipeRepository,
    private val recipeId: String,
    private val timers: CookTimers,
    servings: Int,
    private val saved: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {

    private val step = MutableStateFlow(saved.get<Int>("step") ?: 0)
    private val now = MutableStateFlow(timers.clock())
    private val recipeTimers = timers.state.map { list ->
        list.filter { it.recipeId == recipeId }.associate { it.step to it.state }
    }

    init {
        timers.clearInactive(recipeId)
        viewModelScope.launch {
            recipeTimers.collectLatest { current ->
                while (isActive && current.values.any { it.running }) {
                    now.value = timers.clock()
                    delay(200)
                }
            }
        }
    }

    private var recipeCache: Recipe? = null

    val state: StateFlow<CookUiState> = combine(repo.recipe(recipeId), step, recipeTimers, now) { r, s, t, n ->
        recipeCache = r
        CookUiState(r, servings, s.coerceIn(0, ((r?.steps?.size ?: 1) - 1).coerceAtLeast(0)), t, n)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, CookUiState(servings = servings))

    fun next() = setStep(step.value + 1)
    fun prev() = setStep(step.value - 1)

    fun setStep(i: Int) {
        val max = (recipeCache?.steps?.size ?: 1) - 1
        step.value = i.coerceIn(0, max.coerceAtLeast(0))
        saved["step"] = step.value
    }

    fun toggleTimer(stepIndex: Int) {
        val recipe = recipeCache ?: return
        timers.toggle(recipe, stepIndex)
    }

    fun resetTimer(stepIndex: Int) = timers.reset(recipeId, stepIndex)
}
