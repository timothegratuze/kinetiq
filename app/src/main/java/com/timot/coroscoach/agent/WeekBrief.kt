package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.WeekKind
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Brief d'Argon pour générer une semaine, écrit par l'app (texte déterministe) : semaine visée de la charpente et ses
 * cibles (telles qu'ajustées), ce que l'athlète a relu le dimanche (type de semaine, jours possibles, agenda, notes),
 * le bilan hebdo du coach sur la semaine écoulée,
 * les 3 semaines d'avant face à ce qui a été fait, les séances déjà au calendrier COROS (à mettre à jour plutôt qu'à
 * doubler), jours de course et disponibilités. Charge, forme, statut, fraîcheur et
 * allures de référence sont déjà dans le contexte du coach.
 */
object WeekBrief {
    /** [reduced] : semaine notée « chargée » ou « vacances » par l'athlète, dont le volume réduit est voulu. */
    data class Past(val start: LocalDate, val targetKm: Double?, val doneKm: Double, val runs: Int, val longestKm: Double, val keys: List<String>, val reduced: Boolean = false)

    private val DAY = DateTimeFormatter.ofPattern("EEE d/MM", Locale.FRENCH)
    private val WEEKDAYS = listOf("lun.", "mar.", "mer.", "jeu.", "ven.", "sam.", "dim.")

    /** « 1,3,6 » → jours ISO (1 = lundi). */
    fun days(openDays: String?): List<Int> = openDays.orEmpty().split(',').mapNotNull { it.trim().toIntOrNull()?.takeIf { d -> d in 1..7 } }.distinct().sorted()
    private val SHORT = DateTimeFormatter.ofPattern("d/MM", Locale.FRENCH)

    fun render(
        frame: PlanFrameEntity,
        weeks: List<FrameWeekEntity>,
        target: FrameWeekEntity,
        past: List<Past>,
        planned: List<PlanRow>?,
        availability: String?,
        testDue: Boolean = false,
        /** Bilan hebdo du coach sur la semaine écoulée (fait avant le brief), ou null. */
        review: String? = null,
        /** Ligne natation de [SwimLadder.briefLine], ou null si l'athlète ne nage pas. */
        swim: String? = null,
        /** Volume resté sous la cible depuis 3 semaines ([UnderLoad.detect]), ou null. */
        underLoad: UnderLoad.Signal? = null,
        /** Ligne « Muscu visée » de [StrengthTarget.line], ou null. */
        strengthLine: String? = null,
        /** Ligne vélo de la semaine type ([WeekShape.bikeLine]). */
        bikeLine: String = "Vélo d'endurance en complément si l'athlète en fait.",
    ): String = buildString {
        val start = LocalDate.parse(target.weekStart)
        appendLine("## Brief de la semaine (calculé par l'app)")
        appendLine("Semaine du ${start.format(SHORT)} au ${start.plusDays(6).format(SHORT)} : ${weeks.indexOf(target) + 1}/${weeks.size} de la charpente (${FrameText.title(frame, weeks.size)}).")
        appendLine("Cibles : ${FrameText.line(target)}.")
        appendLine("Pourquoi : ${target.why}" + (target.raceNote?.let { " $it" } ?: ""))
        if (testDue) appendLine("Test de 5 km à placer cette semaine (aucune course ni test depuis 7 semaines) : il recalera les allures de référence.")
        FrameText.kindLabel(target.weekKind)?.let { appendLine("Type de semaine choisi par l'athlète : $it.") }
        appendLine("Jours de course : ${frame.runDays} par semaine" + (availability?.trim()?.trimEnd('.')?.takeIf { it.isNotBlank() }?.let { " ; disponibilités (profil) : $it" } ?: "") + ".")
        days(target.openDays).takeIf { it.isNotEmpty() }?.let { open ->
            appendLine("Jours possibles cette semaine : ${open.joinToString(", ") { WEEKDAYS[it - 1] }} (aucune course les autres jours).")
        }
        target.agendaSummary?.takeIf { it.isNotBlank() }?.let { appendLine("Agenda de la semaine (relu par l'athlète) :\n" + it.lines().filter(String::isNotBlank).joinToString("\n") { "- $it" }) }
        target.athleteNotes?.takeIf { it.isNotBlank() }?.let { appendLine("Notes de l'athlète pour cette semaine : ${it.trim()}") }
        review?.trim()?.takeIf { it.isNotEmpty() }?.let {
            appendLine("Bilan hebdo du coach sur la semaine écoulée (ses recommandations comptent ; les choix de l'athlète ci-dessus priment) :")
            appendLine(if (it.length > REVIEW_MAX) it.take(REVIEW_MAX) + "…" else it)
        }
        appendLine("3 semaines d'avant (charpente face au fait) :")
        past.forEach { p ->
            append("- du ${p.start.format(SHORT)} : ")
            p.targetKm?.let { append("cible ${it.fr(1).removeSuffix(",0")} km, ") }
            append("fait ${p.doneKm.fr(1).removeSuffix(",0")} km en ${p.runs} sortie(s), plus longue ${p.longestKm.fr(1).removeSuffix(",0")} km")
            append(if (p.keys.isEmpty()) ", aucune séance clé" else ", séances clés : ${p.keys.joinToString(", ") { "« $it »" }}")
            appendLine(".")
        }
        underLoad?.let { appendLine("Alerte volume (calculée par l'app) : ${it.brief()}") }
        when {
            planned == null -> appendLine("Calendrier COROS de la semaine non lu : lis-le (queryTrainingSchedule) avant de proposer.")
            planned.isEmpty() -> appendLine("Calendrier COROS de la semaine : vide.")
            else -> {
                appendLine("Déjà au calendrier COROS cette semaine (jamais modifiées : pour en changer une, crée la nouvelle et indique l'ancienne dans `remplace`, l'athlète la supprimera) :")
                planned.forEach { r ->
                    val day = r.isoDate?.let { LocalDate.parse(it).format(DAY) } ?: "?"
                    appendLine("- $day « ${r.title} »" + (r.idInPlan?.let { " (idInPlan $it)" } ?: "") + PlanView.facts(r.details).takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty())
                }
            }
        }
        strengthLine?.let { appendLine(it) }
        appendLine(
            // Règle de placement (jambes, veille, écart) : dans les consignes du modèle (« Entraînement hybride »), pas répétée ici.
            "Muscu : séances de la bibliothèque COROS (queryWorkoutLibrary, puis scheduleWorkout), placées selon « Entraînement hybride » ; " +
                "le correcteur ne lit que leur nom (pas leur contenu) : la règle de la veille d'une séance clé repose sur toi. " +
                (if (target.deload) "$DELOAD_STRENGTH " else "") +
                "$bikeLine Pas de padel.",
        )
        swim?.let { appendLine(it) }
    }.trim()

    /**
     * Semaine allégée de la charpente : la muscu s'allège avec la course. Aligner les semaines allégées des disciplines
     * est une pratique de terrain, sans étude (choix à valider) ; le deload lui-même est un consensus de praticiens, pas
     * une intervention prouvée (Bell 2023, Delphi). Charges gardées : une séance par semaine à intensité gardée entretient
     * la force (Spiering 2021, revue) ; pas d'arrêt complet : une semaine d'arrêt a réduit la force du bas du corps face à
     * l'entraînement continu (Coleman 2024, PeerJ).
     */
    const val DELOAD_STRENGTH =
        "Semaine allégée pour la muscu aussi : charges gardées, moins de séries, loin de l'échec ; pas d'arrêt complet."

    /** Semaine à générer : celle qui commence (lundi suivant, ou aujourd'hui si c'est lundi). */
    fun targetStart(today: LocalDate): LocalDate = FramePlanner.start(today)

    /** Brief de la charpente active pour la semaine du lundi [start] ; null sans charpente ou hors de ses semaines. */
    suspend fun build(
        db: CoachDatabase,
        start: LocalDate,
        today: LocalDate,
        planned: List<PlanRow>?,
        review: String? = null,
        /** Semaine type réglée par l'athlète : natation, vélo, priorité et séances de muscu ([WeekShape]). */
        shape: WeekShape = WeekShape(),
    ): String? {
        val frame = db.frames().active() ?: return null
        val weeks = db.frames().weeks(frame.id)
        val target = weeks.firstOrNull { it.weekStart == start.toString() } ?: return null
        val past = past(db, weeks, start, today)
        val underLoad = underLoad(db, weeks, start, today)
        val inTarget = planned?.filter { r -> r.isoDate?.let { it >= start.toString() && it < start.plusDays(7).toString() } == true }
        val testDue = PaceCalibration.testDue(FrameFlow.paces(db, today), db.races().all(), start)
        val swims = db.swim().since(start.minusWeeks(26).toString()).map { SwimLadder.done(it) }
        val doneLastWeek = db.strength().since(start.minusWeeks(1).toString()).count { it.date < start.toString() }
        val strengthLine = StrengthTarget.line(shape.strength, target, doneLastWeek)
        return render(
            frame, weeks, target, past, inTarget, db.profile().get()?.availability, testDue, review,
            SwimLadder.briefLine(swims, start, shape.swim), underLoad, strengthLine, shape.bikeLine(),
        )
    }

    /** Les [count] semaines avant [start], de la plus ancienne à la plus récente : cible de la charpente face à ce qui a été couru. */
    private suspend fun past(db: CoachDatabase, weeks: List<FrameWeekEntity>, start: LocalDate, today: LocalDate, count: Int = 3): List<Past> {
        val runs = db.metrics().activitiesBetween(start.minusWeeks(count.toLong()).toString(), today.toString())
            .filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN && (it.distanceKm ?: 0.0) > 0 }
        return (count downTo 1).map { k ->
            val from = start.minusWeeks(k.toLong())
            val inWeek = runs.filter { it.date >= from.toString() && it.date < from.plusDays(7).toString() }
            val frameWeek = weeks.firstOrNull { it.weekStart == from.toString() }
            Past(
                start = from,
                targetKm = frameWeek?.effectiveKm,
                reduced = frameWeek?.weekKind.let { it == WeekKind.BUSY || it == WeekKind.HOLIDAY },
                doneKm = inWeek.sumOf { it.distanceKm!! },
                runs = inWeek.size,
                longestKm = inWeek.maxOfOrNull { it.distanceKm!! } ?: 0.0,
                keys = inWeek.filter { KeySession.matches(it.title, it.durationSeconds, runOrBike = true) }.map { it.title },
            )
        }
    }

    /** Volume resté sous la cible depuis 3 semaines, pour la semaine du lundi [start] ; null sans charpente active ou sans alerte. */
    suspend fun underLoad(db: CoachDatabase, start: LocalDate, today: LocalDate): UnderLoad.Signal? {
        val frame = db.frames().active() ?: return null
        return underLoad(db, db.frames().weeks(frame.id), start, today)
    }

    /** Une semaine de plus que le constat : le dimanche du brief, la semaine en cours n'est pas finie (voir [UnderLoad.detect]). */
    private suspend fun underLoad(db: CoachDatabase, weeks: List<FrameWeekEntity>, start: LocalDate, today: LocalDate): UnderLoad.Signal? =
        UnderLoad.detect(past(db, weeks, start, today, UnderLoad.WEEKS + 1), db.status().all(), today)

    /** Bilan joint au brief : au plus ~600 mots, le reste est dans la discussion du bilan. */
    private const val REVIEW_MAX = 4000
}
