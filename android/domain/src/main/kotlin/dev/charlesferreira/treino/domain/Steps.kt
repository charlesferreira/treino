package dev.charlesferreira.treino.domain

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round

/** Passo do + e − da carga. [plates] vem preenchido quando o passo é "1 placa" (máquina). */
data class LoadStep(val kg: Double, val plates: Int? = null)

/**
 * Passo do + e − da carga: 1 kg em todos ([of]). [defaultFor] é o padrão antigo por equipamento,
 * que só o seletor guardado no exercício ainda lê.
 *
 * Padrões antigos:
 * - halteres 2 kg, barra 2 kg (do plano);
 * - máquina 1 placa, com placa de 5 kg quando o exercício não diz outra (do plano);
 * - cabo 2,5 kg: as torres de polia costumam ir de 2,5 em 2,5, e é uma das opções do design;
 * - peso corporal 2 kg: o que se soma é lastro (anilha ou cinto), igual ao halter;
 * - outro 1 kg: o passo mais fino das opções do design, para não pular cargas que a pessoa usa.
 */
object Steps {
    const val DEFAULT_PLATE_KG = 5.0

    /** Opções do seletor "Passo do + e −" no design. */
    val KG_OPTIONS = listOf(1.0, 2.0, 2.5, 5.0)

    fun defaultFor(equipment: Equipment, plateKg: Double? = null): LoadStep = when (equipment) {
        Equipment.DUMBBELL -> LoadStep(2.0)
        Equipment.BARBELL -> LoadStep(2.0)
        Equipment.MACHINE -> LoadStep(plateKg ?: DEFAULT_PLATE_KG, plates = 1)
        Equipment.CABLE -> LoadStep(2.5)
        Equipment.BODYWEIGHT -> LoadStep(2.0)
        Equipment.OTHER -> LoadStep(1.0)
    }

    /** O passo de toda carga. */
    val ONE_KG = LoadStep(1.0)

    /**
     * 1 kg em todo exercício (treino de 2 dez): halteres vão de 1 em 1 kg, e com o par anotado
     * o passo de 2 pulava cargas. O `stepKg` e a placa do exercício ficam guardados, sem uso.
     */
    @Suppress("UNUSED_PARAMETER")
    fun of(exercise: Exercise): LoadStep = ONE_KG

    /**
     * O próximo múltiplo do passo acima. Uma carga fora da grade (25 com passo 2) encaixa nela
     * (26), em vez de seguir ímpar para sempre (27, 29...).
     */
    fun up(weightKg: Double, exercise: Exercise): Double {
        val step = of(exercise).kg
        return clean((floor(weightKg / step + EPS) + 1) * step)
    }

    /** O múltiplo do passo abaixo (25 com passo 2 vai a 24); nunca abaixo de zero. */
    fun down(weightKg: Double, exercise: Exercise): Double {
        val step = of(exercise).kg
        return clean(max(0.0, (ceil(weightKg / step - EPS) - 1) * step))
    }

    private const val EPS = 1e-6

    /** Tira o ruído de ponto flutuante (2,5 + 2,5 + 2,5...). */
    private fun clean(kg: Double): Double = round(kg * 1000) / 1000
}

/**
 * Equipamento deduzido do nome, para o catálogo e os exercícios vindos do PWA (que não tinham
 * esse campo). "halter" no nome é a regra do plano e vem antes de tudo; o resto é palpite que a
 * pessoa corrige na tela do exercício.
 */
object EquipmentGuess {
    private val machine = listOf(
        "maquina", "leg press", "cadeira", "mesa flexora", "flexora", "extensora", "peck deck",
        "smith", "hack", "voador", "graviton",
    )
    private val cable = listOf("polia", "cabo", "corda", "crossover", "face pull", "pulley", "puxada")
    private val bodyweight = listOf(
        "barra fixa", "flexao", "paralelas", "mergulho", "prancha", "elevacao de pernas", "burpee",
        "hollow", "abdominal supra", "abdominal infra",
    )
    private val barbell = listOf("barra", "levantamento terra", "terra sumo")

    fun isDumbbell(name: String): Boolean = normalizeText(name).let { "halter" in it && "barra" !in it }

    fun fromName(name: String, kind: ExerciseKind): Equipment {
        val n = normalizeText(name)
        return when {
            // "Rosca direta (barra ou halteres)": anotada como barra, com o peso todo.
            "halter" in n && "barra" in n -> Equipment.BARBELL
            "halter" in n -> Equipment.DUMBBELL
            kind == ExerciseKind.TIME -> Equipment.OTHER
            machine.any { it in n } -> Equipment.MACHINE
            cable.any { it in n } -> Equipment.CABLE
            bodyweight.any { it in n } -> Equipment.BODYWEIGHT
            barbell.any { it in n } -> Equipment.BARBELL
            else -> Equipment.OTHER
        }
    }
}
