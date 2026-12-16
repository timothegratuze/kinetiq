package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Objectif chiffré suggéré, sans IA, pour une course A ou B sur route qui n'en a pas : prédiction COROS du jour pour
 * la distance (formule de Riegel depuis la distance standard la plus proche sinon), moins la moitié du gain
 * tendanciel des 4 dernières semaines prolongé jusqu'à la course (plafonné à 3 %), arrondi au pas le plus proche.
 * Avec au moins 2 courses comparées ([PredictionCheck]), la prédiction est corrigée de l'écart moyen de COROS
 * sur tes courses, et la conversion de Riegel prend ton exposant personnel quand il est connu.
 * Le coach peut aussi proposer et enregistrer un objectif (update_race), sur demande.
 */
object GoalSuggestion {
    data class Suggestion(val seconds: Int, val goal: String, val prediction: Int, val explanation: String)

    /** Part du gain tendanciel prolongée jusqu'à la course (les progrès ralentissent). */
    const val TREND_SHARE = 0.5
    const val MAX_GAIN = 0.03
    const val RIEGEL = 1.06

    private val TRAIL = Regex("""\b(trail|ultra|skyrace|cross|vertical)\b""", RegexOption.IGNORE_CASE)
    private val DAY = DateTimeFormatter.ofPattern("d MMMM", Locale.FRENCH)

    fun isRoadRun(race: RaceEntity): Boolean =
        !race.sport.contains("bike", true) && !race.sport.contains("vélo", true) && !race.sport.contains("cycl", true) &&
            !race.sport.contains("trail", true) && !TRAIL.containsMatchIn(race.name) && !RaceHistory.isMultisport(race) &&
            !Backyard.isBackyard(race)

    /** Course pour le plaisir ou en accompagnement : pas de temps à viser. */
    private val NO_TIME = Regex("""\b(accompagn\w*|plaisir|fun|caminada|marche|walk|balade|pacer|meneur)\b""", RegexOption.IGNORE_CASE)

    fun isCasual(race: RaceEntity): Boolean = NO_TIME.containsMatchIn(race.name) || NO_TIME.containsMatchIn(race.goal)

    private const val COMPANION = """avec (?:un|une|des|mon|ma|mes) (?:ami|amie|amis|amies|pote|potes|copain|copine|copains|copines)"""
    private val WITH_COMPANION = Regex("""\b$COMPANION\b""", RegexOption.IGNORE_CASE)

    /** Dans les notes, seul un accompagnement explicite compte : « plaisir » ou « meneur » y décrivent aussi une course à fond. */
    private val ACCOMPANIED = Regex("""\b(?:en (?:mode )?accompagnement|en binôme|accompagné $COMPANION)\b""", RegexOption.IGNORE_CASE)

    /**
     * Course pas courue à fond : pour le plaisir, en accompagnement, ou à l'allure d'un ami (« 50:00 avec un ami »). Son
     * temps ne dit rien du niveau : il ne compte ni dans les allures de référence, ni dans l'écart à COROS, ni dans la
     * progression. Elle garde son plan d'allure et son affûtage, contrairement à une course sans temps visé ([isCasual]).
     */
    fun notRaced(race: RaceEntity): Boolean =
        isCasual(race) || WITH_COMPANION.containsMatchIn(race.name) || WITH_COMPANION.containsMatchIn(race.goal) || ACCOMPANIED.containsMatchIn(race.notes)

    /**
     * Course à venir, A ou B, de distance connue, sans temps visé (ni course d'accompagnement ou plaisir, ni backyard :
     * son objectif est un nombre de boucles).
     */
    fun needsGoal(race: RaceEntity, today: LocalDate): Boolean =
        !race.dismissed && race.priority != RacePriority.C && race.date >= today.toString() && race.distanceKm != null &&
            !isCasual(race) && !Backyard.isBackyard(race) && RaceResults.goalSeconds(race.goal, race.distanceKm) == null

    /** Pas d'arrondi trop fin : 5 s sur 5 km, 10 s sur 10 km, 30 s sur semi, 1 min au-delà. */
    fun step(km: Double): Int = when {
        km <= 7 -> 5
        km <= 15 -> 10
        km <= 30 -> 30
        else -> 60
    }

    fun suggest(race: RaceEntity, predictions: List<RacePredictionEntity>, today: LocalDate, check: PredictionCheck.Report? = null): Suggestion? {
        if (!needsGoal(race, today) || !isRoadRun(race)) return null
        // Au-delà du marathon, la formule de Riegel depuis une prédiction marathon ne vaut plus : pas de temps suggéré.
        val km = race.distanceKm?.takeIf { it <= RaceHistory.MAX_KM } ?: return null
        val standard = RaceResults.Standard.of(km)
            ?: RaceResults.Standard.entries.minByOrNull { abs(kotlin.math.ln(km / it.km)) } ?: return null
        val exponent = check?.riegel ?: RIEGEL
        val factor = if (RaceResults.Standard.of(km) != null) 1.0 else (km / standard.km).pow(exponent)
        val correction = check?.let { PredictionCheck.correction(it, standard) }
        val points = predictions.sortedBy { it.date }.mapNotNull { p ->
            val s = Trajectory.seconds(p, standard) ?: return@mapNotNull null
            runCatching { LocalDate.parse(p.date) }.getOrNull()?.let { it to s * factor * (1 + (correction?.share ?: 0.0)) }
        }
        val (lastDate, predicted) = points.lastOrNull() ?: return null
        val raw = predicted / (1 + (correction?.share ?: 0.0))
        val earlier = points.lastOrNull { !it.first.isAfter(lastDate.minusDays(28)) }
            ?: points.firstOrNull()?.takeIf { ChronoUnit.DAYS.between(it.first, lastDate) >= 14 }
        val gainPerWeek = earlier?.let { (d, s) ->
            val weeks = ChronoUnit.DAYS.between(d, lastDate) / 7.0
            if (weeks > 0) (s - predicted) / weeks else 0.0
        } ?: 0.0
        val weeksLeft = ChronoUnit.DAYS.between(today, LocalDate.parse(race.date)).coerceAtLeast(0) / 7.0
        val gain = (gainPerWeek.coerceAtLeast(0.0) * weeksLeft * TREND_SHARE).coerceAtMost(predicted * MAX_GAIN)
        val step = step(km)
        val target = (((predicted - gain) / step).roundToInt() * step)
        val goal = RaceResults.format(target)
        val raceDay = runCatching { LocalDate.parse(race.date).format(DAY) }.getOrDefault(race.date)
        val explanation = buildString {
            append("Prédiction COROS ")
            if (factor != 1.0) {
                append("(${standard.label}, convertie à ${String.format(Locale.FRENCH, "%.1f", km)} km")
                if (check?.riegel != null) append(" avec ton exposant ${String.format(Locale.FRENCH, "%.2f", exponent)}")
                append(") ")
            }
            append(RaceResults.format(raw.roundToInt()))
            correction?.let { c ->
                append(", corrigée à ${RaceResults.format(predicted.roundToInt())} (${PredictionCheck.pct(c.share)}, écart moyen de COROS sur tes ${c.races} ")
                append(if (c.sameDistance) "dernières courses à cette distance)" else "dernières courses)")
            }
            if (gainPerWeek >= 1) {
                val perWeek = gainPerWeek.roundToInt().let { if (it < 60) "$it s" else RaceResults.format(it) }
                append(", progression récente de $perWeek par semaine, prolongée à moitié jusqu'au $raceDay")
            } else {
                append(", sans progression nette ces dernières semaines")
            }
            append(".")
        }
        return Suggestion(target, goal, raw.roundToInt(), explanation)
    }

    /** Message prérempli pour que le coach propose (et enregistre) l'objectif. */
    fun draft(race: RaceEntity, suggestion: Suggestion?): String = buildString {
        append("Propose-moi un objectif chiffré réaliste pour ma course « ${race.name} » (course #${race.id}, ${race.date}")
        race.distanceKm?.let { append(", ${String.format(Locale.FRENCH, "%.1f", it)} km") }
        append(", priorité ${race.priority}) : croise les prédictions COROS, ma trajectoire, ma forme, ma charge et mes courses passées. ")
        append("Donne un temps cible et une fourchette, puis enregistre le temps cible avec update_race quand je suis d'accord.")
        suggestion?.let { append("\nRepère calculé par l'app : ${it.goal} (${it.explanation})") }
    }

    /** Objectif appliqué : le temps en tête, l'ancien texte éventuel (« finir », « plaisir ») conservé. */
    fun applied(race: RaceEntity, suggestion: Suggestion): String = applied(race, suggestion.goal)

    /** Objectif saisi par l'athlète (temps « 40:00 », « 1:31:30 », ou texte) ; un ancien texte (« finir ») est gardé. */
    fun applied(race: RaceEntity, goal: String): String {
        val clean = goal.trim().replace(Regex("""\s+"""), " ")
        return if (race.goal.isBlank()) clean else "$clean · ${race.goal}"
    }

    /**
     * Saisie acceptée : un temps m:ss ou h:mm:ss, ou une fourchette (« 43:00-43:30 »), éventuellement suivi d'un
     * texte ; ou un texte court non vide. [backyard] : aussi une durée en heures (« 15 h ») ou un nombre de boucles
     * (« 15 boucles »), qui ne sont pas un temps à tenir sur une course classique.
     */
    fun isValidGoal(goal: String, backyard: Boolean = false): Boolean {
        val g = goal.trim()
        if (g.isEmpty() || g.length > 60) return false
        return !Regex("""^\d""").containsMatchIn(g) ||
            Regex("""^\d{1,2}:\d{2}(:\d{2})?(\s*[-–]\s*\d{1,2}:\d{2}(:\d{2})?)?(\s.*)?$""").matches(g) ||
            backyard && Regex("""^\d{1,2}\s*(h(\s*\d{1,2})?|boucles?|tours?)(\s.*)?$""", RegexOption.IGNORE_CASE).matches(g)
    }

    /** Objectif modifié par l'athlète : remplace l'ancien tel quel. */
    fun cleaned(goal: String): String = goal.trim().replace(Regex("""\s+"""), " ")
}
