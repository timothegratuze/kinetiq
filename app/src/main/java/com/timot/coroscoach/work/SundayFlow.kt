package com.timot.coroscoach.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.agent.AgendaRules
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.LocalTools
import com.timot.coroscoach.agent.Prompts
import com.timot.coroscoach.agent.RecoveryWeek
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.WeekBrief
import com.timot.coroscoach.agent.WeekShape
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.Events
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Le dimanche : bilan de la semaine écoulée et brief de la semaine qui commence, relus par l'athlète avant Argon.
 * - 18 h : bilan hebdo du coach (rattaché à la semaine), agenda de la semaine lu (une seule fois), brief préparé, une
 *   notification pour les deux (normale, chargée, vacances) qui ouvre l'écran « Semaine prochaine ».
 * - Envoi (écran, ou 22 h sans envoi) : discussion « Semaine du … » en mode plan, génération confiée directement à
 *   Argon avec le brief de l'app ; les séances arrivent en une carte groupée, à valider.
 */
object SundayFlow {
    private val SHORT = DateTimeFormatter.ofPattern("d/MM", Locale.FRENCH)
    private val DAY = DateTimeFormatter.ofPattern("EEE d/MM", Locale.FRENCH)
    private val sending = Mutex()

    /** Lundi de la semaine à relire : le suivant, ou aujourd'hui si c'est lundi. */
    fun targetStart(today: LocalDate): LocalDate = WeekBrief.targetStart(today)

    suspend fun week(db: CoachDatabase, start: LocalDate): Pair<PlanFrameEntity, FrameWeekEntity>? {
        val frame = db.frames().active() ?: return null
        return db.frames().weeks(frame.id).firstOrNull { it.weekStart == start.toString() }?.let { frame to it }
    }

    /** Indisponibilités de la semaine, une ligne par jour (« lun. 2/11 : Voyage ») ; null si l'option est coupée. */
    fun agendaLines(context: Context, settings: Settings, start: LocalDate): String? {
        if (!settings.agendaEnabled) return null
        return AgendaRules.unavailability(AgendaFlow.read(context, start, 7), start, 7)
            .joinToString("\n") { "${it.date.format(DAY)} : ${it.reasons.joinToString(", ")}" }.ifBlank { null }
    }

    /**
     * Agenda du coach : celui relu au brief des semaines en cours et suivante. Null si aucune n'a de brief préparé
     * (lecture du téléphone à la place) ; vide si le brief n'a rien relevé.
     */
    suspend fun agenda(db: CoachDatabase, today: LocalDate): String? {
        val frame = db.frames().active() ?: return null
        val starts = setOf(com.timot.coroscoach.agent.PlanRules.monday(today).toString(), targetStart(today).toString())
        val weeks = db.frames().weeks(frame.id).filter { it.weekStart in starts && it.briefPreparedAt != null }
        if (weeks.isEmpty()) return null
        return weeks.mapNotNull { it.agendaSummary?.takeIf(String::isNotBlank) }.joinToString("\n")
            .ifBlank { "Rien de relevé dans l'agenda au brief du dimanche." }
    }

    /**
     * 18 h (ou bouton de test) : bilan hebdo de la semaine écoulée, agenda lu, brief préparé, une seule notification
     * pour les deux. Texte pour le journal technique.
     */
    suspend fun prepare(context: Context, container: AppContainer, today: LocalDate, notify: Boolean = true): String {
        val start = targetStart(today)
        val (_, unreviewed) = week(container.db, start) ?: return "pas de charpente active pour la semaine du ${start.format(SHORT)}"
        if (unreviewed.briefSentAt != null) return "brief de la semaine du ${start.format(SHORT)} déjà envoyé"
        val review = runCatchingCancellable { review(container, start) }.getOrElse { "bilan en échec : ${it.message}" }
        // Relue après le bilan (plusieurs minutes) : l'athlète a pu ouvrir l'écran entre-temps.
        val (_, week) = week(container.db, start) ?: return "pas de charpente active pour la semaine du ${start.format(SHORT)}"
        // Agenda lu une seule fois : une semaine déjà relue garde ce que l'athlète en a fait.
        val agenda = if (week.briefPreparedAt == null) runCatchingCancellable { agendaLines(context, container.settings.current(), start) }.getOrNull() else week.agendaSummary
        val heat = runCatchingCancellable { heatExpected(container, start) }.getOrNull()
        val prepared = week.copy(agendaSummary = agenda, briefPreparedAt = week.briefPreparedAt ?: System.currentTimeMillis(), heatExpected = heat ?: week.heatExpected)
        container.db.frames().updateWeek(prepared)
        if (notify) Notifier.showWeekBrief(context, prepared, reviewText(container, prepared), alert(container.db, start, today), recovery(container, prepared)?.headline)
        return "brief de la semaine du ${start.format(SHORT)} préparé" + review?.let { " ; $it" }.orEmpty()
    }

    /** Alerte de volume pour la notification du brief (3 semaines sous 85 % de la cible), ou null ; une erreur de lecture ne la bloque pas. */
    suspend fun alert(db: CoachDatabase, start: LocalDate, today: LocalDate): String? = listOfNotNull(
        runCatchingCancellable { pendingAdaptation(db, start) }.getOrNull(),
        runCatchingCancellable { WeekBrief.underLoad(db, start, today) }.getOrNull()?.notice(),
    ).joinToString("\n").ifBlank { null }

    /** Carte d'adaptation proposée au bilan et pas encore validée : après l'envoi du brief, la semaine garde l'ancienne cible. */
    private suspend fun pendingAdaptation(db: CoachDatabase, start: LocalDate): String? {
        val review = week(db, start)?.second?.reviewConversationId ?: return null
        return "Charpente à adapter à ton volume : valide la carte dans le bilan avant l'envoi, sinon cette semaine garde l'ancienne cible."
            .takeIf { db.actions().pending(review).any { it.toolName == LocalTools.ADAPT_FRAME } }
    }

    /** Annonce de la semaine de récup (notification et écran), ou null ; une erreur de lecture ne bloque pas le brief. */
    suspend fun recovery(container: AppContainer, week: FrameWeekEntity): RecoveryWeek.Announcement? =
        runCatchingCancellable { RecoveryWeek.announce(container.db, week, WeekShape.from(container.settings.current())) }.getOrNull()

    /**
     * Bilan hebdo de la semaine écoulée, fait juste avant le brief et rattaché à la semaine [start] : il part dans la
     * notification du brief et dans le texte envoyé à Argon. Null s'il est déjà fait ; sinon le résultat, pour le
     * journal. En échec, rien n'est rattaché : la tâche du bilan hebdo le refait à son heure.
     */
    suspend fun review(container: AppContainer, start: LocalDate): String? {
        if (!container.settings.current().weeklyEnabled) return null
        val (_, week) = week(container.db, start) ?: return null
        if (week.reviewConversationId != null) return null
        if (container.pausedByCap()) return "bilan hebdo : plafond de jetons du jour atteint"
        if (!container.isReady(background = true)) return "bilan hebdo : clé API, accord « Données envoyées » ou COROS manquant"
        val id = container.runner.newConversation(AgentMode.WEEKLY, Prompts.WEEKLY_TRIGGER, hiddenTrigger = true)
        container.runner.run(id, automatic = true)
        if (container.runner.visibleReply(id) == null) {
            val reason = container.runner.lastError(id) ?: "aucune réponse du coach"
            container.runner.discardIfEmpty(id)
            return "bilan hebdo en échec ($reason)"
        }
        link(container.db, start, id)
        return "bilan hebdo fait"
    }

    /** Rattache le bilan [conversationId] à la semaine [start] (relue : le brief a pu changer pendant le bilan). */
    suspend fun link(db: CoachDatabase, start: LocalDate, conversationId: Long) {
        val (_, week) = week(db, start) ?: return
        db.frames().updateWeek(week.copy(reviewConversationId = conversationId))
    }

    /** Vrai si le bilan hebdo est déjà rattaché à la semaine à relire depuis [today] (fait avec le brief). */
    suspend fun reviewed(db: CoachDatabase, today: LocalDate): Boolean = week(db, targetStart(today))?.second?.reviewConversationId != null

    /** Réponse du coach au bilan rattaché à la semaine, ou null. */
    suspend fun reviewText(container: AppContainer, week: FrameWeekEntity): String? =
        week.reviewConversationId?.let { container.runner.visibleReply(it) }

    /** Chaleur prévue sur le créneau habituel d'au moins un jour de la semaine (prévision de 16 jours, gardée 1 h). */
    suspend fun heatExpected(container: AppContainer, start: LocalDate): Boolean {
        val s = container.settings.current()
        val forecast = container.weatherService.forecast(com.timot.coroscoach.weather.WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 16)
        return (0L until 7L).map(start::plusDays).any { day ->
            val hour = com.timot.coroscoach.agent.KeyWeather.usualStart(day, s.keySlotWeekdayHour, s.keySlotWeekendHour)
            com.timot.coroscoach.agent.KeyWeather.hours(forecast, day)[hour]
                ?.let { com.timot.coroscoach.agent.HeatPace.of(it.temp, it.humidity) }?.shown == true
        }
    }

    /** Texte exact envoyé à Argon : brief de l'app avec le calendrier COROS de la semaine (un appel) et le bilan hebdo. */
    suspend fun brief(container: AppContainer, start: LocalDate, today: LocalDate): String? {
        val offset = ChronoUnit.DAYS.between(container.today(), start).toInt()
        val planned = runCatchingCancellable { container.snapshot.fetch(SnapshotSection.SCHEDULE, DateWindow(offset, offset + 6)) }
            .getOrNull()?.let(ScheduleParser::parse)
        val review = week(container.db, start)?.second?.let { reviewText(container, it) }
        val s = container.settings.current()
        return WeekBrief.build(container.db, start, today, planned, review, WeekShape.from(s))
    }

    /**
     * Envoi à Argon, une fois par semaine : discussion « Semaine du … », génération directe. [wait] : attend la fin
     * (tâche du soir) ; sinon lancée en arrière-plan. Renvoie la discussion, ou null sans charpente.
     */
    suspend fun send(container: AppContainer, start: LocalDate, today: LocalDate, wait: Boolean): Long? =
        dispatch(container, start, today, wait)?.conversationId

    /** [mine] : envoyée par cet appel ; faux si elle l'était déjà. */
    private data class Sent(val conversationId: Long, val mine: Boolean)

    private suspend fun dispatch(container: AppContainer, start: LocalDate, today: LocalDate, wait: Boolean): Sent? {
        val (conversationId, text) = sending.withLock {
            val (_, week) = week(container.db, start) ?: return null
            if (week.briefSentAt != null) return week.briefConversationId?.let { Sent(it, mine = false) }
            val text = brief(container, start, today) ?: return null
            val id = container.runner.newConversation(
                AgentMode.PLAN,
                trigger = "[Semaine à générer] Séances de la semaine du ${start.format(SHORT)}, d'après le brief de l'app.",
                title = "Semaine du ${start.format(SHORT)}",
            )
            // Mise à jour ciblée : la semaine lue avant la lecture COROS du brief a pu changer (notes, type de semaine).
            container.db.frames().markBriefSent(week.frameId, week.weekStart, System.currentTimeMillis(), id)
            id to text
        }
        if (wait) container.runner.run(conversationId, text, automatic = true) else container.runner.launch(conversationId, text)
        return Sent(conversationId, mine = true)
    }

    /**
     * Envoi resté sans réponse (tâche arrêtée, téléphone redémarré, échec) : la semaine redevient à envoyer. Faux si le
     * coach a répondu ou répond encore, ou si l'athlète l'a arrêté lui-même.
     */
    private suspend fun reopen(container: AppContainer, week: FrameWeekEntity): Boolean {
        val id = week.briefConversationId ?: return false
        // Tour demandé à l'instant : pas encore dans la liste de ceux qui tournent.
        if (id in container.runner.running.value || System.currentTimeMillis() - (week.briefSentAt ?: 0) < 10_000) return false
        if (container.runner.visibleReply(id) != null || container.db.actions().list(id).isNotEmpty()) return false
        if (container.db.messages().list(id).lastOrNull()?.content == Events.STOPPED) return false
        container.db.frames().unmarkBriefSent(week.frameId, week.weekStart, id)
        container.runner.discardIfEmpty(id)
        return true
    }

    /** 22 h le dimanche : semaine pas encore envoyée, brief envoyé tel quel (préparé au besoin, bilan compris, sans notification). */
    suspend fun sendIfPending(context: Context, container: AppContainer, day: LocalDate, beforeLlm: suspend () -> Unit): String? {
        if (day.dayOfWeek != DayOfWeek.SUNDAY) return null
        val start = targetStart(day)
        val (_, week) = week(container.db, start) ?: return null
        if (week.briefSentAt != null && !reopen(container, week)) return null
        // Envoi sans relecture : seulement si les analyses automatiques ont été activées (« Données envoyées »).
        if (container.pausedByCap()) {
            Notifier.showWeekNotSent(context)
            return "semaine du ${start.format(SHORT)} non envoyée : plafond de jetons du jour atteint"
        }
        if (!container.aiAllowed(background = true)) return "semaine du ${start.format(SHORT)} non envoyée : analyses automatiques désactivées"
        // Passage en premier plan refusé (Android 12+, appli en arrière-plan) : l'envoi part quand même.
        runCatchingCancellable { beforeLlm() }
        if (week.briefPreparedAt == null) prepare(context, container, day, notify = false)
        val sent = dispatch(container, start, day, wait = true) ?: return null
        // Envoyée par l'athlète pendant la préparation : sa génération suit son cours, elle n'est ni jugée ni annulée ici.
        if (!sent.mine) return null
        val id = sent.conversationId
        // Coach sans réponse (réseau, quota) : la semaine redevient à envoyer et l'athlète le sait, au lieu de trouver
        // lundi une semaine « envoyée » et vide.
        if (container.runner.visibleReply(id) == null && container.db.actions().list(id).isEmpty()) {
            val reason = container.runner.lastError(id) ?: "aucune réponse du coach"
            container.db.frames().unmarkBriefSent(week.frameId, week.weekStart, id)
            container.runner.discardIfEmpty(id)
            Notifier.showWeekNotSent(context, "Le coach n'a pas pu répondre (${reason.take(120)})")
            return "semaine du ${start.format(SHORT)} non envoyée : $reason"
        }
        return "semaine du ${start.format(SHORT)} envoyée à Argon sans relecture"
    }
}

/** Brief du dimanche à l'heure réglée (18 h par défaut). */
class SundayPlanningWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val log = RunTracker(applicationContext, "Brief de la semaine")
        val container = (applicationContext as CoachApp).container
        if (!container.settings.current().planningEnabled) return log.skipped("brief du dimanche désactivé")
        return try {
            log.ok(SundayFlow.prepare(applicationContext, container, container.today()))
        } catch (e: Exception) {
            log.error(e, runAttemptCount)
        }
    }
}

/** Raccourcis de la notification du dimanche : type de semaine noté, notification mise à jour. */
class WeekKindReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(EXTRA_KIND) ?: return
        val start = intent.getStringExtra(EXTRA_WEEK)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return
        val container = (context.applicationContext as CoachApp).container
        val pending = goAsync()
        container.appScope.launch {
            try {
                SundayFlow.week(container.db, start)?.let { (_, week) ->
                    val updated = week.copy(weekKind = kind)
                    container.db.frames().updateWeek(updated)
                    Notifier.showWeekBrief(context, updated, SundayFlow.reviewText(container, updated), SundayFlow.alert(container.db, start, container.today()), SundayFlow.recovery(container, updated)?.headline)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.timot.coroscoach.WEEK_KIND"
        const val EXTRA_KIND = "kind"
        const val EXTRA_WEEK = "week_start"
    }
}
