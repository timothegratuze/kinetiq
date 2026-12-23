package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.StrengthProgramEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

/** Exercice d'une séance type et son nombre de séries. Charges et répétitions viennent des séances faites ([StrengthBaseline]). */
@Serializable
data class ProgramExercise(val name: String, val sets: Int)

/**
 * Séance type de l'athlète : ses exercices dans l'ordre et leur nombre de séries. Elle ne change que si l'athlète la
 * change, au bilan d'une séance ou à la main : une séance allégée, interrompue ou faite autrement n'y touche pas.
 * [id] 0 : pas enregistrée, déduite des séances passées.
 */
@Serializable
data class StrengthProgram(
    val id: Long = 0,
    val title: String,
    val exercises: List<ProgramExercise>,
    /** Retirée par l'athlète : plus proposée. */
    val archived: Boolean = false,
    /**
     * Jours (ISO) où elle a été suivie en salle : ces séances restent les siennes même si leurs exercices ne ressemblent
     * plus aux siens (machines occupées, séance type changée depuis). Les autres se devinent ([StrengthHistory]).
     */
    val days: Set<String> = emptySet(),
    /** Jour de sa création (ISO) ; vide si inconnu. */
    val since: String = "",
) {
    val sets: Int get() = exercises.sumOf { it.sets }

    fun exercise(name: String): ProgramExercise? = exercises.firstOrNull { StrengthPlan.key(it.name) == StrengthPlan.key(name) }

    /** Séance type avec les [changes] voulus par l'athlète ; jamais vidée de tous ses exercices. */
    fun with(changes: List<ProgramChange>): StrengthProgram {
        fun same(a: String, b: String?) = b != null && StrengthPlan.key(a) == StrengthPlan.key(b)
        val changed = changes.fold(exercises) { list, c ->
            when (c.kind) {
                ProgramChange.Kind.ADD -> if (list.any { same(it.name, c.name) }) list else list + ProgramExercise(c.name.trim(), c.sets)
                ProgramChange.Kind.SETS -> list.map { if (same(it.name, c.name)) it.copy(sets = c.sets) else it }
                ProgramChange.Kind.REPLACE -> list.map { if (same(it.name, c.instead)) ProgramExercise(c.name.trim(), it.sets) else it }
                ProgramChange.Kind.REMOVE -> list.filterNot { same(it.name, c.name) }
            }
        }
        return if (changed.isEmpty()) this else copy(exercises = changed)
    }
}

/** [wanted], numéroté s'il est déjà pris (« Haut du corps 2 ») : sinon deux séances ne se distinguent plus. */
internal fun freeTitle(wanted: String, taken: Collection<String>): String {
    val used = taken.map(::plainText)
    return generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted $it" }.first { plainText(it) !in used }
}

/** Écart entre la séance type et ce qui a été fait, proposé au bilan ; appliqué seulement si l'athlète le coche. */
data class ProgramChange(val kind: Kind, val name: String, val sets: Int, val before: Int = 0, val instead: String? = null) {
    enum class Kind { ADD, SETS, REPLACE, REMOVE }

    /** Gardée avec la séance en cours ([GymSession.accepted]). */
    val key: String get() = "$kind:${StrengthPlan.key(name)}"

    val label: String get() = when (kind) {
        Kind.ADD -> "Ajouter ${name.trim()}"
        Kind.SETS -> "${name.trim()} : $sets série${if (sets > 1) "s" else ""} au lieu de $before"
        Kind.REPLACE -> "${name.trim()} à la place de ${instead?.trim()}"
        Kind.REMOVE -> "Retirer ${name.trim()}"
    }

    val caption: String get() = when (kind) {
        Kind.ADD -> "$sets série${if (sets > 1) "s" else ""} aujourd'hui"
        Kind.SETS -> "le nombre fait aujourd'hui"
        Kind.REPLACE -> "remplacé aujourd'hui"
        Kind.REMOVE -> "pas fait aujourd'hui"
    }
}

/** Séances types enregistrées : lecture, modification par l'athlète, et suite d'une séance en salle. */
class StrengthPrograms(private val db: CoachDatabase) {
    suspend fun all(): List<StrengthProgram> = db.programs().all().mapNotNull(::read)

    /** Enregistre la séance type et rend son numéro. [createdAt] : début de la séance qui la crée ([finish]). */
    suspend fun save(program: StrengthProgram, createdAt: Long = System.currentTimeMillis()): Long {
        val exercises = program.exercises.map { ProgramExercise(it.name.trim(), it.sets.coerceIn(1, StrengthEntry.MAX_SETS)) }
            .filter { it.name.isNotEmpty() }.distinctBy { StrengthPlan.key(it.name) }
        require(exercises.isNotEmpty()) { "Une séance type a au moins un exercice." }
        val stored = db.programs().all()
        val mine = stored.firstOrNull { it.id == program.id } ?: stored.firstOrNull { it.createdAt == createdAt }
        val title = freeTitle(program.title.trim().ifEmpty { StrengthPlan.title(exercises.map { it.name }) }, stored.filter { it.id != mine?.id && !it.archived }.map { it.title })
        val text = json.encodeToString(LIST, exercises)
        val days = program.days.joinToString(",")
        if (mine == null) return db.programs().insert(StrengthProgramEntity(title = title, exercises = text, days = joinDays(days), createdAt = createdAt))
        val next = mine.copy(title = title, exercises = text, archived = program.archived)
        // Un jour de plus n'est pas une modification : à l'import, il ne fait pas passer cette version avant une autre.
        val updatedAt = if (next == mine) mine.updatedAt else System.currentTimeMillis()
        db.programs().update(next.copy(days = joinDays(mine.days, days), updatedAt = updatedAt))
        return mine.id
    }

    /** Plus proposée ; gardée en base pour que ses séances passées ne la fassent pas revenir. */
    suspend fun archive(id: Long) {
        db.programs().all().firstOrNull { it.id == id }?.let { db.programs().update(it.copy(archived = true, updatedAt = System.currentTimeMillis())) }
    }

    /**
     * Séance en salle enregistrée : note ce jour dans la séance type suivie, avec ce que l'athlète a voulu garder ou
     * changer ([GymSession.programToKeep]). Relancé, il écrit la même chose. Une séance type retirée puis refaite et gardée
     * revient à sa place, sous son nom.
     */
    suspend fun finish(session: GymSession): Long? {
        val program = session.programToKeep() ?: return null
        if (program.id != 0L) return save(program)
        val back = all().firstOrNull { it.archived && StrengthHistory.alike(it, program) }
        return save(if (back != null) program.copy(id = back.id, title = back.title) else program, createdAt = session.startedAt)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val LIST = ListSerializer(ProgramExercise.serializer())

        /** Null si le contenu est illisible ou vide : la séance type est ignorée, jamais proposée à moitié. */
        fun read(entity: StrengthProgramEntity): StrengthProgram? =
            runCatching { json.decodeFromString(LIST, entity.exercises) }.getOrNull()?.takeIf { it.isNotEmpty() }
                ?.let { list ->
                    val since = Instant.ofEpochMilli(entity.createdAt).atZone(ZoneId.systemDefault()).toLocalDate().toString()
                    StrengthProgram(entity.id, entity.title, list, entity.archived, split(entity.days), since)
                }

        private fun split(days: String): Set<String> = days.split(',').filterTo(sortedSetOf()) { it.isNotEmpty() }

        /** Jours suivis réunis : un jour noté le reste. */
        internal fun joinDays(vararg days: String): String = split(days.joinToString(",")).joinToString(",")
    }
}
