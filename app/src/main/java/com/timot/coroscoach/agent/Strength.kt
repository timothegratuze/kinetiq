package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.StrengthSessionEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosMcpClient
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import java.util.Locale

/**
 * Série de muscu : un tour COROS avec des répétitions (les tours sans répétition sont des repos). [rpe] : déclaré.
 * [block] : numéro de l'exercice donné par COROS (tour « 4-2 » : 2e série du 4e), 0 sans numéro. [zone] : partie du corps
 * (« Chest »), seule indication de COROS dans une séance libre.
 */
data class StrengthSet(
    val exercise: String,
    val reps: Int,
    val weightKg: Double,
    val seconds: Double,
    val rpe: Double? = null,
    val lapSets: Int = 0,
    val block: Int = 0,
    val zone: String = "",
)

/** Série faite, gardée telle quelle pour les records : répétitions, charge (0 = poids du corps), RPE déclaré. */
@Serializable
data class SetDone(val reps: Int, val kg: Double, val rpe: Double? = null)

@Serializable
data class ExerciseVolume(
    val name: String,
    val sets: Int,
    val reps: Int,
    val tonnageKg: Double,
    /** Groupes indiqués par l'athlète (biset : tonnage partagé) ; vide = déduit du nom. */
    val muscles: List<MuscleGroup> = emptyList(),
    /** Meilleure série chargée (au sens du 1RM estimé) et son 1RM estimé (Epley) ; 0 au poids du corps. */
    val bestKg: Double = 0.0,
    val bestReps: Int = 0,
    val e1rmKg: Double = 0.0,
    /** RPE déclaré (échelle en répétitions en réserve de Zourdos 2016, 6 à 10), le plus haut de l'exercice ; null sinon. */
    val rpe: Double? = null,
    /** Séries dans l'ordre (vide pour une séance calculée avant la version 4). */
    val series: List<SetDone> = emptyList(),
)

/**
 * Exercice déclaré par l'athlète : [sets] séries consécutives, dans l'ordre de la séance. [reps] et [weightKg] (par
 * série, 0 = poids du corps) remplacent les valeurs de la montre : un programme défilé sans être suivi n'enregistre
 * que les valeurs prévues.
 */
@Serializable
data class StrengthLabel(
    val exercise: String,
    val sets: Int,
    val muscles: List<MuscleGroup> = emptyList(),
    val reps: Int? = null,
    val weightKg: Double? = null,
    /** RPE déclaré (échelle de Zourdos 2016 : 10 = échec, 9 = une répétition en réserve…) ; null si non saisi. */
    val rpe: Double? = null,
)

/** Groupe musculaire principal d'un exercice ; l'ordre est celui de l'affichage à égalité. [key] : valeur des outils du coach. */
enum class MuscleGroup(val label: String, val key: String) {
    CHEST("Pectoraux", "pectoraux"),
    BACK("Dos", "dos"),
    SHOULDERS("Épaules", "epaules"),
    BICEPS("Biceps", "biceps"),
    TRICEPS("Triceps", "triceps"),
    QUADS("Quadriceps", "quadriceps"),
    POSTERIOR("Ischios / fessiers", "ischios_fessiers"),
    CALVES("Mollets", "mollets"),
    CORE("Abdos / gainage", "abdos_gainage"),
    PLYO("Pliométrie", "pliometrie"),
    OTHER("Autre", "autre");

    companion object {
        fun fromKey(key: String): MuscleGroup? = entries.firstOrNull { it.key == key.trim().lowercase() || it.name == key.trim().uppercase() }
    }
}

/**
 * Lit les tours de `queryActivityLapData` d'une séance de muscu (mode 23) : `lapGroups[].laps[]` avec `exerciseNameKey`,
 * `reps`, `time` (s) et `weight`. Après les séries d'un exercice, un tour récapitulatif, à écarter pour ne pas compter
 * deux fois.
 * - Depuis la mise à jour du serveur COROS du 17/12/2026 (constaté le 23/12/2026) : charges en kg (colonne « Weight
 *   (kg) »), séries numérotées (« 4-2 »), récapitulatif au seul numéro de l'exercice (« 4 »). Séance libre : zone du corps
 *   (« Chest », « Legs/Hips ») ou rien.
 * - Avant (constaté le 14/10/2026) : charges en grammes, rien ne distingue un récapitulatif (sa « charge » est le tonnage
 *   des séries), voir [summaryFlags]. Séance libre : tout est nommé « Whole Body ».
 */
object StrengthParser {
    const val SPORT_TYPE = "402"

    /** À incrémenter quand le calcul change : les séances en cache d'une version antérieure sont relues. */
    const val VERSION = 7

    /**
     * 1RM estimé (Epley) d'une série ; au-delà de 15 répétitions l'estimation n'a plus de sens. Une seule répétition :
     * la charge levée est le 1RM (Epley y ajouterait 3,3 %).
     */
    fun e1rm(weightKg: Double, reps: Int): Double = when {
        weightKg <= 0 || reps !in 1..15 -> 0.0
        reps == 1 -> weightKg
        else -> weightKg * (1 + reps / 30.0)
    }
    private val GENERIC = setOf("", "whole body")

    /** Zones que COROS donne à la place d'un nom d'exercice, et leur nom à l'écran. */
    private val ZONES = mapOf(
        "arms" to "Bras",
        "back" to MuscleGroup.BACK.label,
        "chest" to MuscleGroup.CHEST.label,
        "core" to MuscleGroup.CORE.label,
        "legs/hips" to "Jambes / hanches",
        "shoulders" to MuscleGroup.SHOULDERS.label,
    )

    /** Nom changé par COROS le 17/12/2026 : l'ancien est gardé, sinon l'historique de l'exercice se couperait en deux. */
    private val RENAMED = mapOf("Squats" to "Squat")

    /** Numéro d'une série : exercice, puis série dans cet exercice. */
    private val NUMBERED = Regex("""(\d+)-\d+""")

    /** Personne ne soulève une tonne : au-delà, une charge est en grammes, quoi que dise la colonne. */
    private const val MAX_KG = 1000.0

    /** En dessous, une charge gardée est en fait en kilos, lue en grammes (60 kg gardés 0,06). */
    private const val MIN_KG = 0.5

    private val json = Json { ignoreUnknownKeys = true }
    private val LIST = ListSerializer(ExerciseVolume.serializer())
    private val LABELS = ListSerializer(StrengthLabel.serializer())

    fun isStrength(activity: ActivityLogEntity): Boolean =
        activity.sportType == SPORT_TYPE || DashboardStats.category(activity.sport) == DashboardStats.SportCategory.STRENGTH

    fun isStrength(debrief: ActivityDebriefEntity): Boolean =
        debrief.sportType == SPORT_TYPE || DashboardStats.category(debrief.sport) == DashboardStats.SportCategory.STRENGTH

    fun isGeneric(exercise: String): Boolean = exercise.trim().lowercase() in GENERIC

    /** Zone du corps d'une série ([StrengthSet.zone]) en français. */
    fun zoneLabel(zone: String): String = ZONES[zone.lowercase()] ?: zone

    /** Tours avec répétitions, récapitulatifs compris, dans l'ordre de la séance. */
    fun laps(text: String): List<StrengthSet> {
        val root = parseObject(text) ?: return emptyList()
        val inKilos = (root["columns"] as? JsonArray).orEmpty().any {
            val column = it as? JsonObject
            column?.text("name") == "weight" && "kg" in column.text("label").lowercase()
        }
        val groups = root["lapGroups"]?.jsonArray.orEmpty().mapNotNull { group ->
            val g = group as? JsonObject ?: return@mapNotNull null
            val type = g.number("type")?.toInt()
            val laps = g["laps"]?.jsonArray.orEmpty().mapNotNull { lap ->
                val o = lap as? JsonObject ?: return@mapNotNull null
                val reps = o.number("reps")?.toInt() ?: 0
                if (reps <= 0) return@mapNotNull null
                val name = o.text("exerciseNameKey").trim().let { RENAMED[it] ?: it }
                val isZone = name.lowercase() in ZONES
                val weight = o.number("weight") ?: 0.0
                StrengthSet(
                    exercise = if (isZone) "" else name,
                    reps = reps,
                    weightKg = if (inKilos && weight <= MAX_KG) weight else weight / 1000,
                    seconds = o.number("time") ?: 0.0,
                    lapSets = o.number("sets")?.toInt() ?: 0,
                    block = NUMBERED.matchEntire(o.text("lapIndex"))?.groupValues?.get(1)?.toInt() ?: 0,
                    zone = if (isZone) name else "",
                )
            }
            if (laps.isEmpty()) null else type to laps
        }
        return (groups.firstOrNull { it.first == 2 }
            ?: groups.firstOrNull { it.first == 3 }
            ?: groups.firstOrNull { it.first != -1 }
            ?: groups.firstOrNull())?.second.orEmpty()
    }

    /**
     * Repère les tours récapitulatifs : mêmes répétitions que le cumul des séries de l'exercice depuis le
     * dernier récapitulatif, et charge égale à leur tonnage (ou, au poids du corps, durée égale à leur cumul),
     * nombre de séries explicite ou durée cumulée avec charge moyenne/nulle, ou récapitulatif de séance entière.
     */
    fun summaryFlags(laps: List<StrengthSet>): List<Boolean> {
        class Acc(var reps: Int = 0, var tonnage: Double = 0.0, var seconds: Double = 0.0, var count: Int = 0)
        val acc = mutableMapOf<String, Acc>()
        val total = Acc()
        return laps.map { s ->
            val key = s.exercise.lowercase()
            val a = acc.getOrPut(key) { Acc() }
            val byExercise = a.count >= 1 && s.reps == a.reps && (
                (a.tonnage > 0 && abs(s.weightKg - a.tonnage) <= max(0.5, a.tonnage * 0.01) && (a.count >= 2 || s.reps >= 2)) ||
                    (a.tonnage <= 0.0 && s.weightKg <= 0.0 && a.count >= 2 && abs(s.seconds - a.seconds) <= max(3.0, a.seconds * 0.05)) ||
                    (a.count >= 2 && s.lapSets == a.count) ||
                    (a.tonnage > 0 && a.count >= 2 && a.seconds > 0 && abs(s.seconds - a.seconds) <= max(2.0, a.seconds * 0.05) &&
                        (s.weightKg <= 0.0 || abs(s.weightKg - a.tonnage / a.reps) <= 0.5))
                )
            val byTotal = !byExercise && total.count >= 2 && s.reps == total.reps && (
                (total.tonnage > 0 && abs(s.weightKg - total.tonnage) <= max(0.5, total.tonnage * 0.01)) ||
                    (total.tonnage <= 0.0 && s.weightKg <= 0.0 && abs(s.seconds - total.seconds) <= max(3.0, total.seconds * 0.05))
                )
            val summary = byExercise || byTotal
            if (byExercise) {
                acc.remove(key)
            } else if (!byTotal) {
                a.reps += s.reps
                a.tonnage += s.reps * s.weightKg
                a.seconds += s.seconds
                a.count++
                total.reps += s.reps
                total.tonnage += s.reps * s.weightKg
                total.seconds += s.seconds
                total.count++
            }
            summary
        }
    }

    /** Séries effectives : tours avec répétitions, hors récapitulatifs. */
    fun sets(text: String): List<StrengthSet> {
        val laps = laps(text)
        if (laps.any { it.block > 0 }) return laps.filter { it.block > 0 }
        val flags = summaryFlags(laps)
        return laps.filterIndexed { i, _ -> !flags[i] }
    }

    /**
     * Applique les exercices déclarés aux séries, dans l'ordre : le 1er bloc prend les premières séries, etc.
     * Répétitions et charge déclarées remplacent celles de la montre ; une série déclarée au-delà des séries
     * enregistrées est ajoutée si ses répétitions sont données. Au-delà du total déclaré, les séries d'une séance
     * libre restent non attribuées ; celles d'un programme (déclaré parce que l'athlète a fait autre chose) sont
     * écartées : exercices du programme non faits.
     */
    fun applyLabels(sets: List<StrengthSet>, labels: List<StrengthLabel>): Pair<List<StrengthSet>, Map<String, List<MuscleGroup>>> {
        if (labels.isEmpty()) return sets to emptyMap()
        val programmed = sets.any { !isGeneric(it.exercise) }
        val declared = labels.flatMap { label -> List(label.sets.coerceAtLeast(0)) { label } }
        val renamed = declared.mapIndexedNotNull { i, label ->
            val base = sets.getOrNull(i) ?: label.reps?.let { StrengthSet(label.exercise, it, label.weightKg ?: 0.0, 0.0) } ?: return@mapIndexedNotNull null
            base.copy(exercise = label.exercise.trim(), reps = label.reps ?: base.reps, weightKg = label.weightKg ?: base.weightKg, rpe = label.rpe)
        }
        val rest = if (programmed) emptyList() else sets.drop(declared.size)
        return (renamed + rest) to labels.filter { it.muscles.isNotEmpty() }.associate { it.exercise.trim() to it.muscles }
    }

    fun labels(session: StrengthSessionEntity?): List<StrengthLabel> =
        if (session == null || session.labels.isBlank()) emptyList() else runCatching { json.decodeFromString(LABELS, session.labels) }.getOrDefault(emptyList())

    /**
     * Exercices déclarés sur une ancienne lecture, où un récapitulatif pouvait compter pour une série : il en manque
     * aujourd'hui, sans répétitions données (une série ajoutée par l'athlète les a toujours). Autant d'exercices déclarés
     * que COROS en numérote, à une série près chacun : chaque exercice garde les séries du sien, sans décaler les suivants.
     */
    private fun realigned(sets: List<StrengthSet>, labels: List<StrengthLabel>): List<StrengthLabel> {
        var counted = 0
        val missing = labels.count { l -> (counted + l.sets > sets.size && l.reps == null).also { counted += l.sets } }
        val blocks = sets.filter { it.block > 0 }.groupingBy { it.block }.eachCount().values.toList()
        if (missing == 0 || blocks.size != labels.size || labels.zip(blocks).any { (l, n) -> l.sets - n !in 0..1 }) return labels
        return labels.zip(blocks) { l, n -> l.copy(sets = n) }
    }

    fun summarize(activity: ActivityLogEntity, raw: List<StrengthSet>, labels: List<StrengthLabel> = emptyList()): StrengthSessionEntity {
        val declared = realigned(raw, labels)
        val (sets, muscles) = applyLabels(raw, declared)
        val rpe = declared.filter { it.rpe != null }.groupBy { it.exercise.trim() }.mapValues { (_, l) -> l.maxOf { it.rpe!! } }
        val named = sets.filterNot { isGeneric(it.exercise) }
            .groupBy { it.exercise }
            .map { (name, list) ->
                val best = list.maxByOrNull { e1rm(it.weightKg, it.reps) }?.takeIf { e1rm(it.weightKg, it.reps) > 0 }
                ExerciseVolume(
                    name, list.size, list.sumOf { it.reps }, list.sumOf { it.reps * it.weightKg }, muscles[name].orEmpty(),
                    bestKg = best?.weightKg ?: 0.0,
                    bestReps = best?.reps ?: 0,
                    e1rmKg = best?.let { e1rm(it.weightKg, it.reps) } ?: 0.0,
                    rpe = rpe[name],
                    series = list.map { SetDone(it.reps, it.weightKg, it.rpe) },
                )
            }
        return StrengthSessionEntity(
            labelId = activity.labelId,
            date = activity.date,
            tonnageKg = sets.sumOf { it.reps * it.weightKg },
            sets = sets.size,
            reps = sets.sumOf { it.reps },
            bodyweightSets = sets.count { it.weightKg <= 0.0 },
            exercises = if (named.isEmpty()) "" else json.encodeToString(LIST, named),
            parser = VERSION,
            labels = if (declared.isEmpty()) "" else json.encodeToString(LABELS, declared),
        )
    }

    fun exercises(session: StrengthSessionEntity): List<ExerciseVolume> =
        if (session.exercises.isBlank()) emptyList() else runCatching { json.decodeFromString(LIST, session.exercises) }.getOrDefault(emptyList())

    /**
     * Séance gardée depuis le changement d'unité de COROS (17/12/2026) par un calcul qui l'ignorait : à relire. Se voit aux
     * séries d'un exercice ou, sans exercice déclaré, à un tonnage presque nul pour les répétitions faites.
     */
    fun misread(session: StrengthSessionEntity): Boolean = session.parser < VERSION && (
        exercises(session).any { e -> e.series.any { it.kg > 0 && it.kg < MIN_KG } } ||
            (session.tonnageKg > 0 && session.tonnageKg < session.reps * MIN_KG)
        )

    /** Le texte COROS peut entourer le JSON d'un libellé : on garde l'objet le plus large. */
    private fun parseObject(text: String): JsonObject? {
        runCatching { return Json.parseToJsonElement(text).jsonObject }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { Json.parseToJsonElement(text.substring(start, end + 1)).jsonObject }.getOrNull()
    }

    private fun JsonObject.number(key: String): Double? = (get(key) as? JsonPrimitive)?.let {
        it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull()
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

    data class Week(val start: LocalDate, val tonnageKg: Double, val sets: Int, val bodyweightSets: Int)

    /** Tonnage et séries par semaine (lundi) sur les [weeks] dernières semaines, semaine en cours incluse. */
    fun weekly(sessions: List<StrengthSessionEntity>, weeks: Int, today: LocalDate): List<Week> {
        val current = DashboardStats.weekStart(today)
        val grouped = sessions.groupBy { runCatching { DashboardStats.weekStart(LocalDate.parse(it.date)) }.getOrNull() }
        return (weeks - 1 downTo 0).map { current.minusWeeks(it.toLong()) }.map { start ->
            val list = grouped[start].orEmpty()
            Week(start, list.sumOf { it.tonnageKg }, list.sumOf { it.sets }, list.sumOf { it.bodyweightSets })
        }
    }

    fun tonnageLabel(kg: Double): String = "${"%,d".format(Locale.FRENCH, Math.round(kg)).replace(',', ' ')} kg"

    data class MuscleVolume(val group: MuscleGroup, val tonnageKg: Double, val sets: Int)

    /** Répartition par muscle principal ; le tonnage des séances libres (exercices non nommés) reste à part. */
    data class MuscleBreakdown(val muscles: List<MuscleVolume>, val unattributedKg: Double, val freeSessions: Int, val unclassified: List<String>)

    fun byMuscle(sessions: List<StrengthSessionEntity>): MuscleBreakdown {
        val exercises = sessions.flatMap { exercises(it) }
        val named = sessions.sumOf { s -> exercises(s).sumOf { it.tonnageKg } }
        // Biset : chaque groupe compte la série, le tonnage est partagé.
        val shares = exercises.flatMap { ex ->
            val groups = ex.muscles.ifEmpty { Muscles.groups(ex.name) }.distinct()
            groups.map { Triple(it, ex.tonnageKg / groups.size, ex.sets) }
        }
        val totals = shares.groupBy { it.first }.map { (group, list) ->
            MuscleVolume(group, list.sumOf { it.second }, list.sumOf { it.third })
        }.sortedWith(compareByDescending<MuscleVolume> { it.tonnageKg }.thenByDescending { it.sets }.thenBy { it.group.ordinal })
        return MuscleBreakdown(
            muscles = totals,
            unattributedKg = (sessions.sumOf { it.tonnageKg } - named).coerceAtLeast(0.0),
            freeSessions = sessions.count { it.exercises.isBlank() && it.sets > 0 },
            unclassified = exercises.filter { it.muscles.isEmpty() && Muscles.groups(it.name) == listOf(MuscleGroup.OTHER) }.map { it.name }.distinct(),
        )
    }
}

/**
 * Muscle principal d'un exercice d'après son nom (COROS en anglais, ou celui donné au coach en français).
 * Règles par mots-clés, des plus spécifiques aux plus générales, comparées sans accents :
 * « Close-Grip Bench Press » → triceps avant « Bench Press » → pectoraux.
 */
object Muscles {
    private val RULES: List<Pair<MuscleGroup, List<String>>> = listOf(
        MuscleGroup.CALVES to listOf("calf", "calves", "tibialis", "mollet"),
        MuscleGroup.POSTERIOR to listOf(
            "leg curl", "hamstring", "nordic", "romanian", "rdl", "stiff", "straight-leg deadlift", "straight leg deadlift",
            "single leg deadlift", "single-leg deadlift", "good morning", "hip thrust", "glute", "bridge", "abduct", "donkey kick",
            "ischio", "fessier", "roumain", "souleve de terre jambes tendues", "pont",
        ),
        MuscleGroup.PLYO to listOf(
            "bounding", "straight-leg run", "straight leg run", "jump", "skip", "hops", "hopping", "plyo", "high knee", "butt kick", "burpee",
            "saut", "bondissement", "foulees bondissantes", "gammes", "montees de genoux",
        ),
        MuscleGroup.TRICEPS to listOf(
            "tricep", "skull", "pushdown", "push-down", "close-grip bench", "close grip bench", "french press", "bench dip", "kickback", "overhead extension",
            "barre au front", "extension nuque", "dips banc", "developpe couche prise serree",
        ),
        MuscleGroup.BICEPS to listOf("bicep", "hammer", "preacher", "concentration curl", "chin-up curl", "marteau"),
        MuscleGroup.SHOULDERS to listOf(
            "shoulder", "military", "overhead press", "push press", "lateral raise", "front raise", "rear delt", "reverse fly",
            "reverse flye", "face pull", "arnold", "upright row", "delt", "y raise", "pike push",
            "epaule", "elevation lat", "elevations lat", "elevation front", "elevations front", "oiseau", "developpe militaire", "developpe assis", "tirage menton",
        ),
        MuscleGroup.CHEST to listOf(
            "bench press", "chest", "push-up", "push up", "pushup", "fly", "flye", "pec", "dip", "incline press", "decline press",
            "developpe couche", "developpe incline", "developpe decline", "pompe", "ecarte", "bench",
        ),
        MuscleGroup.BACK to listOf(
            "row", "pull-up", "pull up", "pullup", "chin", "pulldown", "pull-down", "pullover", "deadlift", "back extension",
            "hyperextension", "superman", "shrug", "lat ",
            "traction", "tirage", "souleve de terre", "lombaire", " dos ",
        ),
        MuscleGroup.QUADS to listOf(
            "squat", "lunge", "leg press", "leg extension", "step-up", "step up", "bulgarian", "hack", "sissy", "wall sit", "pistol",
            "fente", "presse", "quadri", "chaise",
        ),
        MuscleGroup.CORE to listOf(
            "crunch", "plank", "sit-up", "sit up", "situp", "leg raise", "knee raise", "russian twist", "abdominal", "abs",
            "core", "hollow", "dead bug", "mountain climber", "v-up", "woodchop", "wood chop", "pallof", "rollout", "roll-out", "flutter", "bicycle",
            "abdo", "gainage", "planche", "elevation de jambes", "elevations de jambes",
            "releve de jambes", "releves de jambes", "releve de genoux", "releves de genoux", "releve de buste", "releves de buste", "releve de bassin", "releves de bassin",
        ),
        // Curl seul en dernier : « Leg Curl » est déjà classé en ischios.
        MuscleGroup.BICEPS to listOf("curl"),
    )

    private fun plain(exercise: String): String = " " + plainText(exercise).replace('_', ' ') + " "

    /** Mot clé lu en début de mot : « chin » n'est pas dans « machine », ni « row » dans « narrow » ou « throw ». */
    private fun has(name: String, key: String): Boolean {
        var at = name.indexOf(key)
        while (at >= 0) {
            if (at == 0 || key[0] == ' ' || !name[at - 1].isLetter()) return true
            at = name.indexOf(key, at + 1)
        }
        return false
    }

    fun of(exercise: String): MuscleGroup {
        val name = plain(exercise)
        return RULES.firstOrNull { (_, keys) -> keys.any { has(name, it) } }?.first ?: MuscleGroup.OTHER
    }

    private val COMPOUND = listOf(
        "squat", "deadlift", "souleve", "trap bar", "trap-bar", "hex bar", "hip thrust", "lunge", "fente", "step-up", "step up",
        "leg press", "presse", "bench", "developpe", "military", "overhead press", "push press", "shoulder press", "incline press",
        "decline press", "dip", "row", "tirage", "pulldown", "pull-down", "pull-up", "pull up", "pullup", "traction", "chin-up", "chin up",
    )
    private val ISOLATION = listOf("curl", "extension", "raise", "elevation", "fly", "flye", "ecarte", "kickback", "tirage menton", "upright row")

    /** Mouvement à plusieurs articulations (squat, soulevé, développé, tirage…), d'après son nom. */
    fun compound(exercise: String): Boolean {
        val name = plain(exercise)
        return COMPOUND.any { has(name, it) } && ISOLATION.none { has(name, it) }
    }

    private val BARBELL = listOf("barre", "barbell", "squat", "deadlift", "souleve de terre", "bench press", "developpe couche", "developpe militaire", "hip thrust")

    /** Autre matériel nommé, ou barre au poids différent (trap bar, barre guidée) : pas de calcul de disques. */
    private val NOT_BARBELL = listOf(
        "haltere", "dumbbell", "kettlebell", "goblet", "machine", "smith", "guide", "poulie", "cable", "elastique", "trap", "hex",
        "bulgar", "pistol", "sissy", "hack", "gilet", "barre au front", "barre fixe",
    )

    /** Exercice à la barre olympique, d'après son nom : les disques de chaque côté peuvent être calculés. */
    fun barbell(exercise: String): Boolean {
        val name = plain(exercise)
        return BARBELL.any { has(name, it) } && NOT_BARBELL.none { has(name, it) }
    }

    /** Soulevé de terre complet : conventionnel, sumo ou à la trap bar (les variantes jambes tendues restent aux ischios). */
    private val DEADLIFT = listOf("deadlift", "souleve de terre")
    private val TRAP_BAR = listOf("trap bar", "trap-bar", "trapbar", "hex bar", "hex-bar")

    /**
     * Groupes d'un exercice d'après son nom : celui de [of], sauf le soulevé de terre complet (conventionnel, sumo, trap
     * bar), compté en ischios / fessiers et en dos. Choix à valider : la littérature décrit un mouvement de chaîne
     * postérieure (fessiers, ischios, érecteurs du rachis) sans clé de répartition publiée ; le tonnage est partagé à
     * parts égales entre les deux groupes, comme un biset.
     */
    fun groups(exercise: String): List<MuscleGroup> {
        val group = of(exercise)
        val name = plain(exercise)
        val full = when (group) {
            MuscleGroup.BACK -> DEADLIFT.any { has(name, it) }
            // « Trap bar » seul : nom courant du soulevé de terre à la trap bar.
            MuscleGroup.OTHER -> TRAP_BAR.any { has(name, it) }
            else -> false
        }
        return if (full) listOf(MuscleGroup.POSTERIOR, MuscleGroup.BACK) else listOf(group)
    }
}

/** Récupère le détail des séances de muscu absentes du cache local ou calculées par une version antérieure. */
class StrengthSync(
    private val mcp: CorosMcpClient,
    private val db: CoachDatabase,
) {
    /**
     * Séances depuis [since], et plus anciennes si leurs charges ont été mal lues ([StrengthParser.misread]). [reread] :
     * séances déjà en cache à relire quand même (mesures changées dans COROS), sans les anciennes mal lues : le nombre
     * renvoyé dit à l'appelant si sa séance a été relue.
     */
    suspend fun enrich(since: String, max: Int = 20, reread: Set<String> = emptySet()): Int {
        val known = db.strength().ids(StrengthParser.VERSION).toSet() - reread
        val all = db.strength().all()
        val misread = if (reread.isEmpty()) all.filter(StrengthParser::misread).associate { it.labelId to it.date } else emptyMap()
        val pending = db.metrics().activitiesSince((misread.values + since).min())
            .filter { (it.date >= since || it.labelId in misread) && it.labelId !in known && StrengthParser.isStrength(it) }
            .sortedByDescending { it.date }
            .take(max)
        if (pending.isEmpty()) return 0
        val existing = all.associateBy { it.labelId }
        // Séances saisies dans l'app ([StrengthEntry]) : reprises par la première séance COROS du même jour qui n'était pas
        // déjà finie au début de la séance en salle.
        val manual = all.filter { StrengthEntry.isManual(it.labelId) }.groupBy { it.date }
        val heirs = pending.groupBy { it.date }.mapNotNull { (date, list) ->
            val started = manual[date]?.mapNotNull { StrengthEntry.startedAt(it.labelId) }?.minOrNull()
            list.filter { date in manual && !StrengthEntry.endedBefore(it, started) }.minByOrNull { it.labelId }?.let { date to it.labelId }
        }.toMap()
        val sessions = pending.mapInParallel { activity ->
            // Séance pas encore finie sur la montre : séries partielles, relues à la prochaine synchro.
            val text = fetchLaps(activity)?.takeUnless(LiveActivity::inProgress) ?: return@mapInParallel null
            // Les exercices déclarés au coach pour une séance libre survivent au recalcul.
            val declared = StrengthParser.labels(existing[activity.labelId])
            val labels = if (heirs[activity.date] == activity.labelId) StrengthEntry.merged(declared, manual[activity.date].orEmpty()) else declared
            val sets = StrengthParser.sets(text)
            val session = StrengthParser.summarize(activity, sets, labels)
            // Réponse sans série : garder la séance connue plutôt que de lui faire perdre des séries ou leurs charges.
            val known = existing[activity.labelId]
            session.takeUnless { sets.isEmpty() && known != null && (it.sets < known.sets || it.tonnageKg < known.tonnageKg - 0.01) }
        }.filterNotNull()
        val replaced = sessions.filter { heirs[it.date] == it.labelId }.flatMap { s -> manual[s.date].orEmpty().map { it.labelId } }
        if (sessions.isNotEmpty()) db.strength().upsertReplacing(sessions, replaced)
        return sessions.size
    }

    /** Tours bruts d'une séance (`queryActivityLapData`), ou null si COROS est indisponible. */
    suspend fun fetchLaps(activity: ActivityLogEntity): String? = mcp.callForActivity(LAP_TOOL, activity)

    companion object {
        const val LAP_TOOL = "queryActivityLapData"
    }
}


/**
 * Progression muscu (calculs purs) : 1RM estimé par exercice sur la période, séries hebdomadaires par muscle
 * comparées à une cible, déséquilibres poussée/tirage et haut/bas du corps.
 */
object StrengthStats {
    /** Repère courant d'hypertrophie : 10 à 20 séries par muscle et par semaine. */
    const val TARGET_LOW = 10.0
    const val TARGET_HIGH = 20.0

    data class Progress(
        val name: String,
        val groups: List<MuscleGroup>,
        val points: List<Pair<String, Double>>,
        val latest: Double,
        val first: Double,
        val best: Double,
        val bestSet: String,
    ) {
        val delta: Double get() = latest - first
    }

    /** Exercices nommés avec une série chargée, du plus récemment travaillé au plus ancien. */
    fun progression(sessions: List<StrengthSessionEntity>): List<Progress> {
        val rows = sessions.sortedBy { it.date }.flatMap { s -> StrengthParser.exercises(s).filter { it.e1rmKg > 0 }.map { s.date to it } }
        return rows.groupBy { it.second.name }.map { (name, list) ->
            val best = list.maxBy { it.second.e1rmKg }.second
            Progress(
                name = name,
                groups = list.last().second.muscles.ifEmpty { Muscles.groups(name) },
                points = list.map { it.first to it.second.e1rmKg },
                latest = list.last().second.e1rmKg,
                first = list.first().second.e1rmKg,
                best = best.e1rmKg,
                bestSet = "${best.bestReps} × ${"%.1f".format(Locale.FRENCH, best.bestKg).removeSuffix(",0").removeSuffix(".0")} kg",
            )
        }.sortedByDescending { p -> p.points.last().first }
    }

    enum class Level(val label: String) { LOW("sous la cible"), OK("dans la cible"), HIGH("au-dessus") }

    fun level(setsPerWeek: Double): Level = when {
        setsPerWeek < TARGET_LOW -> Level.LOW
        setsPerWeek > TARGET_HIGH -> Level.HIGH
        else -> Level.OK
    }

    private val PUSH = setOf(MuscleGroup.CHEST, MuscleGroup.SHOULDERS, MuscleGroup.TRICEPS)
    private val PULL = setOf(MuscleGroup.BACK, MuscleGroup.BICEPS)
    private val LOWER = setOf(MuscleGroup.QUADS, MuscleGroup.POSTERIOR, MuscleGroup.CALVES)

    /** Alertes lisibles ; rien sous 12 séries sur la période (trop peu pour conclure). */
    fun imbalances(muscles: List<StrengthParser.MuscleVolume>): List<String> {
        fun sets(groups: Set<MuscleGroup>) = muscles.filter { it.group in groups }.sumOf { it.sets }
        val push = sets(PUSH)
        val pull = sets(PULL)
        val lower = sets(LOWER)
        val upper = push + pull
        if (upper + lower < 12) return emptyList()
        return buildList {
            if (push > 0 && pull < push * 0.8) add("Plus de poussée que de tirage ($push contre $pull séries) : ajoute du dos et des biceps.")
            if (pull > 0 && push < pull * 0.6) add("Peu de poussée ($push contre $pull séries de tirage) : pectoraux, épaules, triceps.")
            if (upper > 0 && lower < upper * 0.5) add("Bas du corps peu travaillé ($lower séries contre $upper pour le haut) : quadriceps, ischios, fessiers, mollets.")
        }
    }
}
