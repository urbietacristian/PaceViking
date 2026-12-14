package com.example.paceviking.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * A strength guide: a list of exercises done in order, the whole list repeated
 * [rounds] times ("Repetir 3x"). Unlike a [WorkoutSession] it has no timeline —
 * it is a reference card, read in the gym and edited at will.
 */
@Entity(tableName = "guides")
data class KettlebellGuide(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val rounds: Int = 1,
    val orderIndex: Int = 0,
    // Free text shown under the guide: the variant and how to run it
    // ("Opción A - EMOM: ...").
    val notes: String = "",
    // Unused since DB v12: equipment is decided per set (and per exercise variant),
    // not per guide. The column stays because SQLite cannot cheaply drop it.
    val usesEquipment: Boolean = true
)

const val GEAR_KETTLEBELL = "Kettlebell"

/**
 * What is held for a set: the kind of [gear] (kettlebell, weighted backpack, anything
 * typed), how many pieces ([count] 0 = no equipment, 1 or 2) and the kg of each.
 * [w2] only means something with two pieces, which need not weigh the same.
 */
data class Equipment(
    val gear: String = GEAR_KETTLEBELL,
    val count: Int = 0,
    val w1: Double? = null,
    val w2: Double? = null
) {
    val none: Boolean get() = count <= 0

    /** Count within 0..2 and no weight left over for a piece that isn't there. */
    fun normalized(): Equipment {
        val c = count.coerceIn(0, 2)
        return copy(count = c, w1 = if (c >= 1) w1 else null, w2 = if (c >= 2) w2 else null)
    }

    fun sameGear(other: String): Boolean = gear.trim().equals(other.trim(), ignoreCase = true)

    companion object {
        val NONE = Equipment(count = 0)
    }
}

fun GuideSet.equipment() = Equipment(gear, bellCount, weight1Kg, weight2Kg)
fun GuideRun.equipment() = Equipment(gear, bellCount, weight1Kg, weight2Kg)

/**
 * A harder or easier way to do an exercise ("Desde las rodillas", "Con salto").
 * [gear] is what it is done with ("" = nothing), so picking the variant also puts
 * that equipment in hand, or takes it away.
 */
data class ExerciseVariant(val name: String, val gear: String = "")

// Stored in one text column, a line per variant: "Mochila|Con mochila", "0|Estándar".
// "0" = no equipment and "1" = kettlebell are what v12 wrote, so they still read.
fun encodeVariants(variants: List<ExerciseVariant>): String =
    variants.filter { it.name.isNotBlank() }.joinToString("\n") {
        (it.gear.trim().replace('|', ' ').replace('\n', ' ').ifBlank { "0" }) + "|" +
            it.name.trim().replace('\n', ' ')
    }

fun parseVariants(text: String): List<ExerciseVariant> =
    text.lines().mapNotNull { line ->
        val bar = line.indexOf('|')
        if (bar < 1 || bar == line.lastIndex) return@mapNotNull null
        val gear = when (val g = line.substring(0, bar)) {
            "0" -> ""
            "1" -> GEAR_KETTLEBELL
            else -> g
        }
        ExerciseVariant(line.substring(bar + 1), gear)
    }

/**
 * [reps] is free text ("8-12 reps", "30 s por lado") because kettlebell work is
 * prescribed in ranges and units a number column could not hold.
 * [restSeconds] = 0 means no rest line is shown.
 */
@Entity(
    tableName = "guide_exercises",
    foreignKeys = [
        ForeignKey(
            entity = KettlebellGuide::class,
            parentColumns = ["id"],
            childColumns = ["guideId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("guideId")]
)
data class GuideExercise(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val guideId: Long,
    val name: String,
    val reps: String,
    val restSeconds: Int,
    val orderIndex: Int,
    // EMOM: the set starts on the minute and the rest is whatever is left of it,
    // so it replaces [restSeconds] and shrinks the slower the reps were.
    val restUntilMinute: Boolean = false,
    // Encoded [ExerciseVariant]s, empty = a single way of doing it.
    val variants: String = "",
    // A hold (plank, dead hang, L-sit): done against a stopwatch and logged in
    // seconds; [reps] is then the target ("20-30 s"), its last number the goal.
    val timed: Boolean = false
)

/**
 * One pass through a guide. It deliberately has no foreign key to [KettlebellGuide]
 * and keeps its own copy of the title: editing a guide re-inserts its exercises,
 * and the history must keep saying what was actually done. [finishedAt] stays
 * null for a run that was abandoned part-way. Epoch millis.
 */
@Entity(tableName = "guide_runs")
data class GuideRun(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val guideId: Long,
    val guideTitle: String,
    val startedAt: Long,
    val finishedAt: Long? = null,
    // Equipment, set before the run and editable afterwards: [bellCount] is 1
    // or 2 (0 = never recorded, as for runs saved before this existed) and the
    // weights are kg per bell; [weight2Kg] only means something with two bells,
    // which need not weigh the same. Null weight = not recorded.
    val bellCount: Int = 0,
    val weight1Kg: Double? = null,
    val weight2Kg: Double? = null,
    // What kind of equipment the counts above refer to (kettlebell until v13).
    val gear: String = GEAR_KETTLEBELL
)

/**
 * One confirmed set: what was prescribed ([target]) and what was done. [round]
 * is 1-based. All times are measured by the app, never typed in:
 * [workSeconds] runs from the set appearing until HECHO; the rest that followed
 * was planned for [restPlannedSeconds] (0 = none, e.g. after the last set) and
 * really lasted [restTakenSeconds] — shorter when [restSkipped], longer if
 * extended with +15 s.
 */
@Entity(
    tableName = "guide_sets",
    foreignKeys = [
        ForeignKey(
            entity = GuideRun::class,
            parentColumns = ["id"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("runId")]
)
data class GuideSet(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: Long,
    val exerciseName: String,
    val round: Int,
    val target: String,
    val repsDone: Int,
    val orderIndex: Int,
    val workSeconds: Int = 0,
    val restPlannedSeconds: Int = 0,
    val restTakenSeconds: Int = 0,
    val restSkipped: Boolean = false,
    // The bells in hand for this set (0 = none, as for bodyweight work); may differ
    // from set to set. Sets saved before equipment existed also read 0.
    val bellCount: Int = 0,
    val weight1Kg: Double? = null,
    val weight2Kg: Double? = null,
    // Name of the exercise variant done ("" = the exercise has none).
    val variant: String = "",
    // Kind of equipment [bellCount] counts (kettlebell, backpack…); meaningless when 0.
    val gear: String = GEAR_KETTLEBELL,
    // A hold: [repsDone] is then the seconds held, not repetitions.
    val timed: Boolean = false
)

/** One set of an exercise's whole history, with the run it belongs to (progress screen). */
data class ExerciseHistorySet(
    @Embedded val set: GuideSet,
    val startedAt: Long,
    val guideTitle: String
)

/** How an exercise name is matched across runs and guides: case and spaces aside. */
fun exerciseKey(name: String): String = name.trim().lowercase()

data class RunWithSets(
    @Embedded val run: GuideRun,
    @Relation(parentColumn = "id", entityColumn = "runId")
    val sets: List<GuideSet>
)

data class GuideWithExercises(
    @Embedded val guide: KettlebellGuide,
    // @Relation does not guarantee order — sort by orderIndex before using.
    @Relation(parentColumn = "id", entityColumn = "guideId")
    val exercises: List<GuideExercise>
)
