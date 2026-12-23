package com.timot.coroscoach.work

import android.content.Context
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.AgentRunner
import com.timot.coroscoach.agent.BlockReview
import com.timot.coroscoach.agent.ChatLabels
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.FrameFlow
import com.timot.coroscoach.agent.Backyard
import com.timot.coroscoach.agent.KeyWeather
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.RaceDuplicates
import com.timot.coroscoach.agent.RaceHistory
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.agent.RacePacing
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.Taper
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.weather.WeatherPlace
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Ancienne tâche de 19 h, réunie dans la tâche du soir ([EveningFlow]) : annulée à la planification. */
class RacePrepWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = Result.success()
}

object RaceFlow {
    /** Jours avant la course pour le briefing automatique. */
    const val BRIEF_DAYS_BEFORE = 2L

    /** Horizon du repérage des courses : tout ce que COROS accepte de planifier (J+90), pour voir la course objectif tôt. */
    const val DETECT_DAYS = 89

    /**
     * Ajoute les courses repérées dans le calendrier COROS (90 j) ; ne recrée jamais une course ignorée, ni une course
     * déjà là ce jour-là sous un autre nom (saisie à la main, ou séance COROS renommée).
     */
    suspend fun syncFromCoros(container: AppContainer, scheduleText: String? = null): Int {
        val text = scheduleText ?: container.snapshot.fetch(SnapshotSection.SCHEDULE, DateWindow(0, DETECT_DAYS)) ?: return 0
        val existing = container.db.races().all().toMutableList()
        var added = 0
        RaceDetector.detect(ScheduleParser.parse(text)).forEach { detected ->
            val race = RaceEntity(
                name = detected.name,
                date = detected.date,
                distanceKm = detected.distanceKm,
                priority = detected.priority,
                // Temps visé écrit dans le nom COROS (« 43:00-43:30 ») : repris comme objectif.
                goal = RaceLabels.goalFromName(detected.name, detected.distanceKm).orEmpty(),
                sport = detected.sport,
                elevationGainM = detected.elevationGainM,
                source = "coros",
            )
            // Même règle que add_race : une course par jour, triathlon à part.
            val known = existing.any {
                it.date == race.date && (it.name == race.name || it.source == "coros" || RaceHistory.isTriathlon(it) == RaceHistory.isTriathlon(race))
            }
            if (!known) {
                container.db.races().insert(race)
                existing += race
                added++
            }
        }
        return added
    }

    /**
     * Courses en double ([RaceDuplicates]) mises dans « Courses ignorées », où elles restent réactivables ; la première
     * enregistrée est gardée. Renvoie le nombre de doublons écartés.
     */
    suspend fun ignoreDuplicates(db: CoachDatabase): Int = db.withTransaction {
        val duplicates = RaceDuplicates.find(db.races().all())
        duplicates.forEach { d ->
            db.races().update(d.kept)
            db.races().update(d.extra.copy(dismissed = true))
        }
        duplicates.size
    }

    /** Courses dans 0 à 2 jours dont le briefing reste à faire. */
    suspend fun dueBriefs(container: AppContainer): List<RaceEntity> {
        val today = container.today()
        return container.db.races().between(today.toString(), today.plusDays(BRIEF_DAYS_BEFORE).toString()).filter { !it.briefSent }
    }

    /**
     * Briefing des courses dans 0 à 2 jours qui n'en ont pas encore. [beforeLlm] est appelé avant le premier appel
     * à l'IA (passage en premier plan de la tâche). Renvoie le nombre de briefings en échec (retentés au passage suivant).
     */
    suspend fun briefDueRaces(context: Context, container: AppContainer, beforeLlm: suspend () -> Unit = {}): Int {
        val due = dueBriefs(container)
        if (due.isEmpty()) return 0
        // Briefing en tâche de fond : clé, accord d'envoi et analyses automatiques ; sinon un simple rappel.
        val hasKey = container.aiAllowed(background = true)
        var failed = 0
        var foreground = false
        // Seul le plafond de jetons du jour bloque : briefing reporté au soir suivant s'il reste avant la course (J-2). La
        // tâche passe le soir : reporté de J-1, il arriverait après la course, un simple rappel vaut mieux.
        val postponed = !hasKey && container.pausedByCap()
        for (race in due) {
            if (postponed && race.priority != RacePriority.C && (RaceDetector.daysUntil(race, container.today()) ?: 0) > 1) continue
            if (race.priority == RacePriority.C || !hasKey) {
                Notifier.showRaceReminder(context, race)
                container.db.races().update(race.copy(briefSent = true))
                continue
            }
            if (!foreground) {
                runCatchingCancellable { beforeLlm() }
                    .onFailure { container.techLog.note("Premier plan", "échec", "briefing de course (limite de 10 min) : " + TechLog.describe(it)) }
                foreground = true
            }
            // Briefing déjà commencé mais sans réponse : on relance la même discussion plutôt que d'en ouvrir une autre.
            val conversationId = race.briefConversationId?.takeIf { container.db.conversations().get(it) != null }
                ?: startBrief(container, race, markSent = false)
            container.runner.run(conversationId, automatic = true)
            val reply = container.runner.visibleReply(conversationId)
            val current = container.db.races().get(race.id) ?: race
            if (reply == null) {
                failed++
                // Jour J sans briefing : au moins le rappel, et on n'insiste plus.
                if ((RaceDetector.daysUntil(race) ?: 0) <= 0) {
                    Notifier.showRaceReminder(context, race)
                    container.db.races().update(current.copy(briefSent = true))
                }
                continue
            }
            container.db.races().update(current.copy(briefSent = true, briefConversationId = conversationId))
            val summary = reply.lineSequence().map { it.trim().trim('*', '#', ' ') }.firstOrNull { it.isNotBlank() } ?: reply
            Notifier.show(context, conversationId, "Briefing : ${race.name}", summary.take(140), reply.take(600))
        }
        return failed
    }

    /**
     * Crée la conversation de briefing (sans l'exécuter) et la rattache à la course. [markSent] : faux pour le
     * briefing automatique, qui n'est compté comme envoyé qu'une fois la réponse du coach reçue.
     */
    suspend fun startBrief(container: AppContainer, race: RaceEntity, markSent: Boolean = true): Long {
        val days = RaceDetector.daysUntil(race) ?: 0
        val pacing = runCatchingCancellable { pacing(container, race) }.getOrNull()
        val trigger = buildString {
            append("[Briefing automatique] Prépare-moi pour ma course : ${RaceDetector.describe(race)}.")
            append(if (days > 0) " Elle a lieu dans $days jour(s)." else " C'est aujourd'hui.")
            pacing?.let { append("\nPlan d'allure calculé par l'app (sans IA) :\n$it") }
        }
        val conversationId = container.runner.newConversation(AgentMode.RACE, trigger, hiddenTrigger = true, title = ChatLabels.briefTitle(race))
        container.db.races().update(race.copy(briefSent = race.briefSent || markSent, briefConversationId = conversationId))
        return conversationId
    }

    /** Message (caché) qui lance le bilan de fin de bloc. */
    fun blockTrigger(race: RaceEntity): String =
        "[Bilan de fin de bloc automatique] Fais le bilan du bloc qui s'achève avec ma course « ${race.name} » et donne-moi le cap du bloc suivant."

    /**
     * Crée la discussion du bilan de fin de bloc (mode du bilan mensuel, chiffres du bloc) et la rattache à la
     * course ; le coach retrouve le bloc par ce lien.
     */
    suspend fun startBlockReview(container: AppContainer, race: RaceEntity): Long = startBlockReview(container.db, container.runner, race)

    private suspend fun startBlockReview(db: CoachDatabase, runner: AgentRunner, race: RaceEntity): Long {
        val id = runner.newConversation(AgentMode.MONTHLY, blockTrigger(race), hiddenTrigger = true, title = BlockReview.TITLE_PREFIX + race.name)
        db.races().update((db.races().get(race.id) ?: race).copy(blockReviewConversationId = id))
        return id
    }

    /**
     * Bilans de fin de bloc dus (course A ou B passée qui clôt un bloc d'au moins 4 semaines, voir [BlockReview]).
     * Renvoie le nombre de bilans envoyés et en échec.
     */
    suspend fun reviewDueBlocks(context: Context, container: AppContainer, beforeLlm: suspend () -> Unit = {}): Pair<Int, Int> {
        if (!container.aiAllowed(background = true)) return 0 to 0
        return reviewBlocks(
            container.db,
            container.runner,
            container.today(),
            beforeLlm = {
                runCatchingCancellable { beforeLlm() }
                    .onFailure { container.techLog.note("Premier plan", "échec", "bilan de bloc (limite de 10 min) : " + TechLog.describe(it)) }
            },
        ) { race, conversationId, reply ->
            val summary = reply.lineSequence().map { it.trim().trim('*', '#', ' ') }.firstOrNull { it.isNotBlank() } ?: reply
            Notifier.show(context, conversationId, "Bilan de bloc : ${race.name}", summary.take(140), reply.take(600))
        }
    }

    /**
     * Bilan fait quand sa discussion a une réponse du coach, ou que l'athlète l'a supprimée (lien
     * [com.timot.coroscoach.data.db.BLOCK_REVIEW_DELETED]). Commencé sans réponse
     * (tâche arrêtée, processus tué) : relancé dans la même discussion au passage suivant, comme le briefing. Sans
     * réponse du coach, la discussion vide est retirée et le bilan retenté (7 jours au plus) ; restée vide après ces
     * 7 jours, elle est retirée aussi.
     */
    internal suspend fun reviewBlocks(
        db: CoachDatabase,
        runner: AgentRunner,
        today: LocalDate,
        beforeLlm: suspend () -> Unit = {},
        notify: suspend (RaceEntity, Long, String) -> Unit,
    ): Pair<Int, Int> {
        val races = db.races().all()
        races.filter { BlockReview.expired(it, today) }.forEach { race ->
            val id = race.blockReviewConversationId ?: return@forEach
            if (id !in runner.running.value && runner.visibleReply(id) == null && runner.discardIfEmpty(id)) {
                db.races().update(race.copy(blockReviewConversationId = null))
            }
        }
        val due = races.filter { BlockReview.due(it, races, today) && pendingReview(db, runner, it) }
        if (due.isEmpty()) return 0 to 0
        beforeLlm()
        var sent = 0
        var failed = 0
        for (race in due) {
            // Suite du bloc : brouillon de charpente (prochaine course A, sinon base), repris par le bilan et dans Plan.
            runCatchingCancellable { FrameFlow.afterRace(db, race, today) }
            val conversationId = race.blockReviewConversationId ?: startBlockReview(db, runner, race)
            runner.run(conversationId, automatic = true)
            val reply = runner.visibleReply(conversationId)
            if (reply == null) {
                failed++
                runner.discardIfEmpty(conversationId)
                db.races().get(race.id)?.let { db.races().update(it.copy(blockReviewConversationId = null)) }
                continue
            }
            sent++
            notify(race, conversationId, reply)
        }
        return sent to failed
    }

    /** Bilan à (re)lancer : pas encore de discussion, ou discussion sans réponse qu'aucun tour ne traite en ce moment. */
    private suspend fun pendingReview(db: CoachDatabase, runner: AgentRunner, race: RaceEntity): Boolean {
        val id = race.blockReviewConversationId ?: return true
        if (db.conversations().get(id) == null || id in runner.running.value) return false
        return runner.visibleReply(id) == null
    }

    /**
     * Plan d'allure de la course (temps visé chiffré, course sur route) ou plan par boucle d'un backyard, avec la
     * météo prévue à l'heure habituelle des séances quand la course est dans les 15 jours ; null sans temps visé.
     */
    suspend fun pacing(container: AppContainer, race: RaceEntity): String? {
        val loops = Backyard.plan(race)
        val plan = if (loops == null) RacePacing.plan(race) ?: return null else null
        val date = runCatching { LocalDate.parse(race.date) }.getOrNull()
        val weather = date?.takeIf { ChronoUnit.DAYS.between(container.today(), it) in 0..15 }?.let { day ->
            runCatchingCancellable {
                val s = container.settings.current()
                // 16 jours, comme l'onglet Plan et le ravitaillement : la même prévision gardée en cache sert à tous.
                val forecast = container.weatherService.forecast(WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 16)
                val hour = KeyWeather.usualStart(day, s.keySlotWeekdayHour, s.keySlotWeekendHour)
                KeyWeather.hours(forecast, day)[hour]?.let { h -> RacePacing.Weather(hour, h.temp, h.feels, h.wind, h.gusts, h.rainProb, h.humidity) }
            }.getOrNull()
        }
        return if (loops != null) Backyard.describe(loops, weather) else RacePacing.describe(plan!!, weather)
    }

    /** Affûtage de [race] (écran Courses), d'après le calendrier COROS des 4 prochaines semaines ; null si COROS ne répond pas. */
    suspend fun taper(container: AppContainer, race: RaceEntity): String? {
        val schedule = runCatchingCancellable { container.snapshot.planSchedule() }.getOrNull() ?: return null
        return TaperFlow.assess(container, schedule, race)?.let { Taper.describe(it, container.today()) }
    }

    /** Dernière réponse du briefing (pour la donner au débrief de course). */
    suspend fun briefExcerpt(container: AppContainer, race: RaceEntity, maxChars: Int = 1_500): String? {
        val id = race.briefConversationId ?: return null
        return container.db.messages().list(id)
            .lastOrNull { it.role == Role.ASSISTANT && !it.hidden && !it.content.isNullOrBlank() }
            ?.content?.take(maxChars)
    }
}
