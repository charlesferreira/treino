package dev.charlesferreira.treino.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.round

/**
 * Unidade em que um exercício de tempo é mostrado e anotado. O valor guardado é sempre em minutos
 * (`minutes`, `minutesMin`, `minutesMax`), como no PWA; a unidade só muda a tela.
 */
@Serializable
enum class TimeUnit {
    @SerialName("min") MINUTES,

    /** Prancha, isometria: segundos inteiros. */
    @SerialName("s") SECONDS,
}

object TimeUnits {
    /** Minutos guardados → número na unidade (segundos inteiros). */
    fun fromMinutes(minutes: Double, unit: TimeUnit): Double = when (unit) {
        TimeUnit.MINUTES -> minutes
        TimeUnit.SECONDS -> round(minutes * 60)
    }

    /** Número na unidade → minutos guardados. */
    fun toMinutes(value: Double, unit: TimeUnit): Double = when (unit) {
        TimeUnit.MINUTES -> value
        TimeUnit.SECONDS -> value / 60
    }

    /** Passo do + e −, na unidade: 1 min ou 5 s. */
    fun step(unit: TimeUnit): Double = when (unit) {
        TimeUnit.MINUTES -> 1.0
        TimeUnit.SECONDS -> 5.0
    }

    fun up(minutes: Double, unit: TimeUnit): Double =
        toMinutes(fromMinutes(minutes, unit) + step(unit), unit)

    fun down(minutes: Double, unit: TimeUnit): Double =
        toMinutes(max(0.0, fromMinutes(minutes, unit) - step(unit)), unit)

    /** "min" ou "s". */
    fun suffix(unit: TimeUnit): String = when (unit) {
        TimeUnit.MINUTES -> "min"
        TimeUnit.SECONDS -> "s"
    }

    /** "Minutos" ou "Segundos": o rótulo do campo. */
    fun label(unit: TimeUnit): String = when (unit) {
        TimeUnit.MINUTES -> "Minutos"
        TimeUnit.SECONDS -> "Segundos"
    }

    /** "0,5" ou "30": só o número. Segundos sem separador de milhar ("2400"), para o campo aceitar como está. */
    fun number(minutes: Double, unit: TimeUnit): String = when (unit) {
        TimeUnit.MINUTES -> PtBr.number(minutes)
        TimeUnit.SECONDS -> fromMinutes(minutes, unit).toLong().toString()
    }

    /** "35 min", "30 s". */
    fun text(minutes: Double, unit: TimeUnit): String = "${number(minutes, unit)} ${suffix(unit)}"

    /** "30–60" (sem a unidade); um lado só quando os dois são iguais; nulo sem nenhum. */
    fun range(min: Double?, max: Double?, unit: TimeUnit): String? {
        val lo = min?.let { number(it, unit) }
        val hi = max?.let { number(it, unit) }
        return when {
            lo != null && hi != null && lo != hi -> "$lo–$hi"
            else -> lo ?: hi
        }
    }
}
