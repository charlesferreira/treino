package dev.charlesferreira.treino.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.charlesferreira.treino.data.TreinoRepository
import dev.charlesferreira.treino.domain.Exercise
import dev.charlesferreira.treino.domain.ExerciseKind
import dev.charlesferreira.treino.domain.PtBr
import dev.charlesferreira.treino.domain.Workout
import dev.charlesferreira.treino.domain.WorkoutItem
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Decides the start: onboarding while the database is empty. Null while loading. */
class RootViewModel(repository: TreinoRepository) : ViewModel() {
    val hasData: StateFlow<Boolean?> = repository.observeHasData()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Today's workout under way: the whole app is that workout, without the tab bar. */
    val workoutRunning: StateFlow<Boolean> = repository.observeWorkoutRunning()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
}

class OnboardingViewModel(private val repository: TreinoRepository) : ViewModel() {
    /** "Criar meu primeiro treino": saves the name and seeds the exercise catalog. */
    fun start(name: String, then: () -> Unit) {
        viewModelScope.launch {
            repository.settings.setProfileName(name)
            repository.seedCatalog()
            then()
        }
    }
}

/** "3 × 8–12", "1 × 30–40 min", "3 × 30–60 s". */
fun target(item: WorkoutItem, exercise: Exercise?): String {
    val time = exercise?.kind == ExerciseKind.TIME
    val range = if (time) {
        dev.charlesferreira.treino.domain.TimeUnits.range(item.minutesMin, item.minutesMax, exercise!!.timeUnit)
            ?.let { "$it ${dev.charlesferreira.treino.domain.TimeUnits.suffix(exercise.timeUnit)}" }
    } else {
        rangeText(item.repsMin?.toString(), item.repsMax?.toString())
    }
    return if (range == null) "${item.sets} séries" else "${item.sets} × $range"
}

private fun rangeText(min: String?, max: String?): String? = when {
    min != null && max != null && min != max -> "$min–$max"
    min != null -> min
    max != null -> max
    else -> null
}

private val WEEKDAYS = listOf("Segunda", "Terça", "Quarta", "Quinta", "Sexta", "Sábado", "Domingo")

/** "Quinta, 26 nov", the header's eyebrow. */
fun weekdayLabel(date: String): String =
    "${WEEKDAYS[LocalDate.parse(date).dayOfWeek.value - 1]}, ${PtBr.shortDate(date)}"
