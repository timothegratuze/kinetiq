package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Ultra en boucles (« backyard ») : une boucle de 6,706 km à finir dans l'heure, un départ toutes les heures,
 * jusqu'à l'abandon (24 boucles = 100 miles). L'objectif est un nombre de boucles, porté par la distance de la
 * course (boucles × 6,706 km) : ni temps visé ni allure continue, mais un temps de boucle et une pause.
 * Repères d'entraînement et de course (temps de boucle de 50 à 55 min, simulations de 3 à 6 boucles, une séance de
 * qualité par semaine, sorties longues enchaînées le week-end, marche active, renforcement) d'après le guide de
 * préparation d'une backyard publié par RunMotion ; ce qu'il ne chiffre pas (volume, plafond de sortie longue,
 * affûtage) vient de la charpente ([RaceModels.ULTRA]).
 * Recoupé avec : De Pauw et coll. 2024 (Eur J Sport Sci, 12 ultra-coureurs entraînés sur une backyard : 8,9 puis
 * 7,9 km/h, soit 45 à 51 min par boucle, 12 min de pause en moyenne, 5 % de marche, effort perçu en forte hausse à
 * fréquence cardiaque stable) ; Benchetrit et coll. 2024 (PLoS One : vigilance dégradée après la course, moins
 * quand le sommeil de la semaine d'avant était bon) ; la prise de position de l'ISSN sur l'ultra-marathon (Tiller
 * et coll. 2019) pour le ravitaillement ; des plans d'entraîneurs (Vert.run, Multiday Running) pour la sortie de nuit.
 */
object Backyard {
    const val SPORT = "backyard"
    const val LOOP_KM = 6.706
    const val LOOP_MIN = 60

    /** Temps de boucle repère (min) : pas plus vite, pour garder 5 à 10 min de pause sans se griller. */
    const val LOOP_FAST_MIN = 50
    const val LOOP_SLOW_MIN = 55

    /**
     * Simulation à l'entraînement : nombre de boucles enchaînées en repartant à l'heure pile. Jusqu'à 6, au-delà du
     * plafond de sortie longue, et une boucle de plus que la plus longue sortie des 30 jours au lieu de 10 % (choix
     * de l'athlète ; le correcteur [PlanRules] ne l'accepte que pour ces séances).
     */
    const val SIM_MIN_LOOPS = 3
    const val SIM_MAX_LOOPS = 6

    private val NAME = Regex("""\bbackyard\b""", RegexOption.IGNORE_CASE)

    fun isBackyard(sport: String, name: String): Boolean = sport == SPORT || NAME.containsMatchIn(name)

    fun isBackyard(race: RaceEntity): Boolean = isBackyard(race.sport, race.name)

    /** Boucles qui couvrent [km] : 100 km = 15 boucles (100,6 km). */
    fun loops(km: Double): Int = (km / LOOP_KM).roundToInt().coerceAtLeast(1)

    fun km(loops: Int): Double = loops * LOOP_KM

    data class Plan(val loops: Int) {
        val km: Double get() = km(loops)
    }

    /** Objectif en boucles d'un backyard à la distance connue ; null sinon. */
    fun plan(race: RaceEntity): Plan? = if (isBackyard(race)) race.distanceKm?.takeIf { it > 0 }?.let { Plan(loops(it)) } else null

    private fun kmText(km: Double) = String.format(Locale.FRENCH, "%.1f", km) + " km"

    private fun boucles(n: Int) = if (n == 1) "1 boucle" else "$n boucles"

    private fun pace(loopMin: Int) = Pace.format(loopMin * 60 / LOOP_KM)

    private val loopKm = String.format(Locale.FRENCH, "%.3f", LOOP_KM)

    /** « 15 boucles (100,6 km) ». */
    fun label(plan: Plan): String = "${boucles(plan.loops)} (${kmText(plan.km)})"

    /** Boucles de passage : chacune jusqu'à 6, puis toutes les 5, et la dernière. */
    fun marks(loops: Int): List<Int> = if (loops <= 6) (1..loops).toList() else ((5 until loops step 5) + loops)

    private val window = "$LOOP_FAST_MIN à $LOOP_SLOW_MIN min (${pace(LOOP_FAST_MIN)} à ${pace(LOOP_SLOW_MIN)}/km)"

    /** Une boucle dure une heure : les repères horaires de l'ISSN (ultra-marathon, 2019) valent par boucle. */
    private val FUEL = "${Hydration.ULTRA_CARBS_GH.first} à ${Hydration.ULTRA_CARBS_GH.last} g de glucides dans 150 à 400 kcal (du solide aussi, 5 à 10 g de protéines), " +
        "450 à 750 mL de boisson salée (plus de ${Hydration.ULTRA_SODIUM_MG_L} mg de sodium par litre) ; repères de l'ISSN pour l'ultra, à tester à l'entraînement"

    /** Plan par boucle (écran Courses, briefing de course). */
    fun describe(p: Plan, weather: RacePacing.Weather? = null): String = buildString {
        appendLine("Format : boucle de $loopKm km, un départ toutes les heures ; une boucle non finie dans l'heure élimine.")
        appendLine("Objectif : ${label(p)} en ${p.loops} h.")
        appendLine(
            "Temps de boucle : il suffit de finir sous $LOOP_MIN min (${pace(LOOP_MIN)}/km). Repère : $window, pas plus vite, soit " +
                "${LOOP_MIN - LOOP_SLOW_MIN} à ${LOOP_MIN - LOOP_FAST_MIN} min de pause ; même temps de boucle du début à la fin, marche active dans les montées dès la première boucle.",
        )
        appendLine("Passages : " + marks(p.loops).joinToString(" · ") { "boucle $it = ${kmText(km(it))} à $it h" } + ".")
        appendLine(
            "Pause, la même à chaque boucle : boire et manger dès l'arrivée, vérifier le matériel, adapter la tenue, s'asseoir si possible, " +
                "être au départ 1 à 2 min avant l'heure. Frontale pour la nuit, micro-siestes entre les boucles si besoin.",
        )
        appendLine("Ravitaillement par boucle : $FUEL.")
        weather?.let { appendLine(RacePacing.weather(it)) }
    }.trim()

    /** Contexte du coach : format, objectif en boucles, conséquences sur l'entraînement et le jour de course. */
    fun guidance(race: RaceEntity): String {
        val p = plan(race)
        return buildString {
            appendLine("« ${race.name} » (${race.date}) est un ultra en boucles (backyard) : boucle de $loopKm km, un départ toutes les heures, élimination si la boucle n'est pas finie dans l'heure.")
            if (p != null) {
                appendLine("- Objectif : ${label(p)} en ${p.loops} h. Il s'exprime en boucles : pas de temps visé ni d'allure continue.")
            } else {
                appendLine("- Objectif en boucles non renseigné : demande-le (distance de la course = boucles × $loopKm km).")
            }
            appendLine(
                "- Temps de boucle repère : $window, pas plus vite, le reste de l'heure en pause ; régularité avant tout, course et marche active alternées. " +
                    "Mesuré chez des ultra-coureurs entraînés (De Pauw 2024) : 45 à 51 min par boucle, 12 min de pause, 5 % de marche, effort perçu en forte hausse à fréquence cardiaque stable.",
            )
            appendLine(
                "- Entraînement : l'essentiel en endurance fondamentale, le volume hebdomadaire comptant plus que l'allure sur 100 km (Tanda et Knechtle 2015) ; " +
                    "au plus une séance de qualité par semaine (seuil ou fractionné long) ; " +
                    "sorties longues enchaînées samedi et dimanche pour apprendre à courir fatigué (phase spécifique de la charpente) ; " +
                    "simulations de $SIM_MIN_LOOPS à $SIM_MAX_LOOPS boucles de 6,7 km en repartant à l'heure pile, avec la routine de pause et le ravitaillement de course, " +
                    "dont une en soirée ou de nuit : nomme-les « Simulation backyard N boucles », seules ces séances peuvent dépasser le plafond de sortie longue de la charpente " +
                    "($SIM_MAX_LOOPS boucles au plus, une boucle de plus au maximum que la plus longue sortie des 30 jours) ; marche rapide à travailler ; " +
                    "1 à 2 séances de renforcement par semaine. Ne cherche pas des sorties toujours plus longues.",
            )
            appendLine("- Ravitaillement par boucle : $FUEL ; caféine gardée pour la nuit et la fin de course.")
            append("- Jour de course : même routine de pause à chaque boucle, frontale et micro-siestes pour la nuit ; sommeil soigné la semaine d'avant (vigilance mieux tenue, Benchetrit 2024).")
        }
    }
}
