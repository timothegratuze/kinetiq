package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Applique [PlanRules] aux écritures d'un tour du coach. Les faits (activités et charges en base, courses, calendrier
 * COROS) sont lus au premier besoin puis gardés pour le tour ; les propositions encore en attente de la discussion
 * sont relues à chaque écriture, pour qu'une semaine proposée séance par séance soit jugée en entier.
 */
class PlanGuard(private val db: CoachDatabase, private val coros: CorosTools, private val today: LocalDate) {
    private val json = Json { ignoreUnknownKeys = true }
    private var facts: PlanRules.Facts? = null

    /** Vrai une fois le calendrier COROS lu jusqu'à la dernière séance vérifiée. */
    val scheduleRead: Boolean get() = readUntil?.let { !needed.isAfter(it) } == true

    /** Dernier jour demandé à COROS, lu ou non : une lecture en échec n'est pas refaite pour chaque séance du tour. */
    private var askedUntil: LocalDate = today

    /** Dernier jour du calendrier vraiment lu ; null tant que rien n'a été lu. */
    private var readUntil: LocalDate? = null

    /** Lendemain de la dernière séance vérifiée : le calendrier doit aller jusque-là. */
    private var needed: LocalDate = today

    /** [replaces] : idInPlan de la séance que cette nouvelle séance remplace (supprimée à la main par l'athlète) ; [self] : carte relue, déjà en attente. */
    suspend fun review(conversationId: Long, tool: String, args: kotlinx.serialization.json.JsonObject, replaces: String? = null, self: Long? = null): List<PlanRules.Violation> {
        // Seules les séances datées passent les règles : une autre écriture ou une date illisible est signalée sur la carte.
        if (!PlanRules.dated(tool)) return listOf(unchecked("seules les séances datées sont vérifiées (outil $tool)"))
        val date = PlanRules.parse(tool, args, null)?.date ?: return listOf(unchecked("date de séance illisible"))
        val f = facts(date.plusDays(1))
        // Séance de la bibliothèque : son nom (natation ou muscu) se lit dans la bibliothèque COROS, par le workoutId.
        val names = if ("course" !in args && "workoutId" in args) library() else emptyMap()
        val p = PlanRules.parse(tool, args, f.runPaceSec, names)?.let { if (replaces != null && it.replaces == null) it.copy(replaces = replaces) else it } ?: return emptyList()
        val others = db.actions().pending(conversationId).filter { it.id != self }.mapNotNull { a ->
            runCatchingCancellable { json.parseToJsonElement(a.argumentsJson).jsonObject }.getOrNull()
                ?.let { PlanRules.parse(a.toolName, it, f.runPaceSec, library.orEmpty()) }
                ?.let { o -> if (o.replaces == null && a.replacesIdInPlan != null) o.copy(replaces = a.replacesIdInPlan) else o }
        }
        // Séance déjà remplacée par une carte envoyée : encore au calendrier tant que l'athlète ne l'a pas supprimée, elle
        // ne compte plus (sinon l'ancienne et la nouvelle s'additionnent, et la suite d'un lot serait bloquée).
        val gone = db.actions().list(conversationId).filter { it.status == ActionStatus.EXECUTED }.mapNotNull { it.replacesIdInPlan }.toSet()
        val current = if (gone.isEmpty()) f else f.copy(planned = f.planned?.filterNot { it.idInPlan?.toString() in gone })
        return PlanRules.check(p, others, current)
    }

    private fun unchecked(why: String) =
        PlanRules.Violation(PlanRules.Level.SOFT, "Non vérifiée par le correcteur de l'app ($why) : relis-la avant de valider.")

    /** Noms des séances de la bibliothèque COROS par workoutId, lus une fois par tour ; vide si la lecture échoue. */
    private var library: Map<String, String>? = null

    private suspend fun library(): Map<String, String> = library ?: runCatchingCancellable {
        val tool = coros.tools().orEmpty().firstOrNull { it.name == LIBRARY_TOOL } ?: return@runCatchingCancellable null
        coros.call(tool.name, ArgFiller.fill(tool.properties, tool.required, DateWindow(0, 0), today))
            .takeUnless { it.isError }?.text?.let(PlanRules::libraryNames)
    }.getOrNull().orEmpty().also { library = it }

    private suspend fun facts(until: LocalDate): PlanRules.Facts {
        needed = until
        facts?.let { known -> if (!until.isAfter(askedUntil)) return known }
        val days = ChronoUnit.DAYS.between(today, until).coerceIn(SCHEDULE_DAYS, PlanRules.MAX_DAYS_AHEAD + 1)
        askedUntil = today.plusDays(days)
        val planned = runCatchingCancellable {
            val tool = coros.tools().orEmpty().firstOrNull { it.name == SnapshotSection.SCHEDULE.tool } ?: return@runCatchingCancellable null
            coros.call(tool.name, ArgFiller.fill(tool.properties, tool.required, DateWindow(0, days.toInt()), today))
                .takeUnless { it.isError }?.text?.let(ScheduleParser::parse)
        }.getOrNull()
        if (planned != null) readUntil = askedUntil
        val known = facts ?: return load(planned).also { facts = it }
        // Relecture plus loin en échec : les semaines déjà lues restent comptées, et la carte dit où la lecture s'arrête.
        return (if (planned != null) known.copy(planned = planned, plannedUntil = null) else known.copy(plannedUntil = readUntil)).also { facts = it }
    }

    private suspend fun load(planned: List<PlanRow>?): PlanRules.Facts {
        // Assez d'historique pour les 4 semaines de hausse et la plus longue sortie des 30 jours.
        val since = minOf(PlanRules.monday(today).minusWeeks(PlanRules.RISING_WEEKS.toLong()), today.minusDays(30))
        val tl = db.details().between(since.toString(), today.toString()).associate { it.labelId to it.corosLoad }
        val done = db.metrics().activitiesBetween(since.toString(), today.toString()).map { a ->
            val run = DashboardStats.category(a.sport) == DashboardStats.SportCategory.RUN
            PlanRules.Done(
                date = LocalDate.parse(a.date),
                run = run,
                km = a.distanceKm ?: 0.0,
                key = run && KeySession.matches(a.title, a.durationSeconds, runOrBike = true),
                tl = tl[a.labelId],
            ) to a.durationSeconds
        }
        val history = db.metrics().activitiesBetween(today.minusDays(PlanRules.RETURN_HISTORY_DAYS).toString(), today.toString())
        val month = today.minusDays(28)
        val recentRuns = done.filter { (d, s) -> d.run && !d.date.isBefore(month) && d.date.isBefore(today) && d.km > 0 && (s ?: 0) > 0 }
        val runPace = recentRuns.takeIf { it.isNotEmpty() }?.let { r -> r.sumOf { it.second ?: 0 } / r.sumOf { it.first.km } }
        val loaded = recentRuns.filter { it.first.tl != null }
        val tlPerMin = loaded.takeIf { it.isNotEmpty() }?.let { r -> r.sumOf { it.first.tl ?: 0 } / (r.sumOf { it.second ?: 0 } / 60.0) }
        // Charge chronique : au moins 3 semaines de fiches COROS, comme le ratio de l'écran Suivi. Moyenne sur les semaines
        // que ces fiches couvrent : divisée par 4 avec 3 semaines lues, elle ferait passer une semaine normale pour un pic.
        val withTl = done.filter { (d, _) -> d.tl != null && !d.date.isBefore(month) && d.date.isBefore(today) }
        val covered = db.details().firstDate()?.let { ChronoUnit.DAYS.between(LocalDate.parse(it), today) / 7.0 } ?: 0.0
        val chronic = withTl.takeIf { it.isNotEmpty() && covered >= 3 }?.let { w -> w.sumOf { it.first.tl ?: 0 } / covered.coerceAtMost(4.0) }
        return PlanRules.Facts(
            today = today,
            done = done.map { it.first },
            planned = planned,
            races = db.races().between(today.toString(), today.plusDays(PlanRules.MAX_DAYS_AHEAD + 1).toString()),
            runPaceSec = runPace,
            tlPerMin = tlPerMin,
            chronicTl = chronic,
            // Reprise : référence de sortie longue cherchée plus loin que les 30 jours des autres règles.
            longRun90Km = longestRun(history, today),
            activitiesKnown = history.isNotEmpty(),
            frame = db.frames().active()?.let { db.frames().weeks(it.id) }.orEmpty(),
            paces = FrameFlow.paces(db, today),
            // Muscu faite : séance clé sur des jambes chargées signalée ; illisible, la règle se tait.
            freshness = runCatchingCancellable { Wellbeing.load(db, today, withHabits = false).freshness }.getOrDefault(emptyList()),
        )
    }

    private companion object {
        /** Calendrier lu au moins sur 5 semaines : semaine en cours et suivantes. */
        const val SCHEDULE_DAYS = 35L

        const val LIBRARY_TOOL = "queryWorkoutLibrary"
    }
}

/** Plus longue course (km) du journal d'activités avant [today] ; null sans course mesurée. */
internal fun longestRun(activities: List<com.timot.coroscoach.data.db.ActivityLogEntity>, today: LocalDate): Double? =
    activities.filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN && it.date < today.toString() }
        .maxOfOrNull { it.distanceKm ?: 0.0 }?.takeIf { it > 0 }
