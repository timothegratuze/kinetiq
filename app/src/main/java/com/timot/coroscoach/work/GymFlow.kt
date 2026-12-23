package com.timot.coroscoach.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.agent.GymExercise
import com.timot.coroscoach.agent.GymSession
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthRecords
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.widget.WidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Séance en cours à la salle : chaque action (écran ou bouton de la notification) change l'état enregistré, puis règle
 * l'alarme de fin de repos et la notification d'après lui. L'alarme est exacte : le repos sonne à l'heure, téléphone
 * verrouillé ou app fermée par le système.
 */
object GymFlow {
    private const val ALARM_REQUEST = 1013
    private const val IDLE_REQUEST = 1014

    fun begin(context: Context, container: AppContainer, session: GymSession) {
        container.gym.update { it ?: session }
        refresh(context, container)
    }

    /** Applique [change] à la séance en cours ; sans séance, rien ne se passe. */
    fun act(context: Context, container: AppContainer, change: (GymSession) -> GymSession): GymSession? {
        val session = container.gym.update { it?.let(change)?.copy(activeAt = container.clock.millis()) }
        refresh(context, container)
        return session
    }

    /** Séance abandonnée ou enregistrée : plus rien à l'écran, ni alarme ni notification. */
    fun clear(context: Context, container: AppContainer) {
        container.gym.update { null }
        refresh(context, container)
    }

    /** Alarme et notification remises d'accord avec l'état enregistré. */
    fun refresh(context: Context, container: AppContainer) {
        val session = container.gym.session.value
        val rest = session?.rest
        val alarms = context.getSystemService(AlarmManager::class.java)
        remind(context, container, alarms, session)
        if (session == null || rest == null) {
            alarms.cancel(alarm(context))
            Notifier.cancelGym(context)
            return
        }
        if (rest.endsAt <= container.clock.millis()) {
            // Repos déjà fini (ou raccourci sous le temps écoulé) : l'annonce de la série suivante reste, s'il y en a une.
            alarms.cancel(alarm(context))
            Notifier.cancelRest(context)
            return
        }
        // Android 12 : l'autorisation peut avoir été retirée ; l'alarme approximative vaut mieux que rien.
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        if (exact) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, rest.endsAt, alarm(context))
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, rest.endsAt, alarm(context))
        }
        Notifier.showRest(context, session, rest)
    }

    /**
     * Séance laissée là avec des séries notées : un rappel, une seule fois, [GymSession.IDLE_MS] après le dernier geste.
     * À quelques minutes près : pas besoin d'une alarme exacte.
     */
    private fun remind(context: Context, container: AppContainer, alarms: AlarmManager, session: GymSession?) {
        Notifier.cancelGymIdle(context)
        val pending = broadcast(context, GymReceiver.ACTION_IDLE, IDLE_REQUEST)
        if (session == null || session.setsDone == 0 || session.idle(container.clock.millis())) {
            alarms.cancel(pending)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, session.idleAt, pending)
        }
    }

    /** Rappel arrivé : rien si la séance a repris, est en cours d'enregistrement ou n'existe plus. */
    fun idle(context: Context, container: AppContainer) {
        val session = container.gym.session.value ?: return
        if (container.gym.saving.value || session.setsDone == 0 || !session.idle(container.clock.millis() + 1_000)) return
        Notifier.showGymIdle(context, session)
    }

    /** Fin du repos : prévient, sauf si le repos a été passé ou prolongé pendant que l'alarme arrivait. */
    fun restOver(context: Context, container: AppContainer) {
        val session = container.gym.session.value ?: return
        val rest = session.rest ?: return
        if (rest.endsAt > container.clock.millis() + 1_000) return
        Notifier.showRestOver(context, session)
    }

    /**
     * Séance enregistrée comme une saisie de l'écran « Séance de muscu », à la suite de ce qui est déjà déclaré ce
     * jour-là, puis fermée ; gardée en cas d'erreur. Menée à bout même si l'écran est quitté, et la séance ne change pas
     * pendant ce temps : aucune série n'est perdue ni comptée deux fois.
     */
    suspend fun save(context: Context, container: AppContainer): StrengthEntry.Result = withContext(NonCancellable) {
        val session = container.gym.freeze()
            ?: return@withContext StrengthEntry.Result.Error(if (container.gym.saving.value) "Enregistrement déjà en cours." else "Aucune séance en cours.")
        var left: GymSession? = session
        val result = runCatchingCancellable {
            val entry = container.strengthEntry
            val date = runCatching { LocalDate.parse(session.date) }.getOrDefault(container.today())
            val before = session.before ?: entry.declared(date, session.startedAt)
            left = withContext(Dispatchers.IO) { session.copy(before = before).also(container.gym::keep) }
            entry.saveSession(date, before + session.rows(), container.today(), session.startedAt).also {
                if (it is StrengthEntry.Result.Saved) {
                    // Avant de fermer la séance : coupé ici, l'enregistrement relancé écrit la même séance type.
                    container.strengthPrograms.finish(session)
                    left = null
                } else {
                    // Refusée : rien n'a été écrit, un nouvel essai relira ce qui est déclaré.
                    left = session.copy(before = null)
                }
            }
        }.getOrElse { StrengthEntry.Result.Error("Enregistrement impossible : ${it.message}") }
        container.gym.release(left)
        refresh(context, container)
        if (result is StrengthEntry.Result.Saved) {
            // La question « Muscu à saisir » de cette séance n'a plus lieu d'être.
            Notifier.cancelDebrief(context, result.labelId)
            // Le widget ne propose plus de démarrer la muscu.
            runCatchingCancellable { WidgetUpdater.redraw(context) }
        }
        result
    }

    private fun alarm(context: Context): PendingIntent = broadcast(context, GymReceiver.ACTION_REST_OVER, ALARM_REQUEST)

    /** [announced] : exercice dont la notification annonce la série suivante, repris par « Série faite ». */
    internal fun broadcast(context: Context, action: String, requestCode: Int, announced: GymExercise? = null): PendingIntent {
        val intent = Intent(context, GymReceiver::class.java).setAction(action)
        announced?.let { intent.putExtra(GymReceiver.EXTRA_EXERCISE, it.name).putExtra(GymReceiver.EXTRA_RANK, it.done.size) }
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** « Squat, série 3 sur 5 : 5 × 102,5 kg » ; null si la séance n'a plus rien à proposer. */
    fun nextLine(session: GymSession): String? {
        val e = session.exercise ?: return null
        val rank = "série ${e.done.size + 1}" + if (e.done.size < e.planned) " sur ${e.planned}" else ""
        return "${e.name.trim()}, $rank" + (e.next?.let { " : ${StrengthRecords.setLabel(it.reps, it.kg)}" } ?: "")
    }
}

/** Fin du repos et rappel d'une séance oubliée (alarmes), boutons de la notification de repos. */
class GymReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as CoachApp).container
        when (intent.action) {
            ACTION_REST_OVER -> GymFlow.restOver(context, container)
            ACTION_IDLE -> GymFlow.idle(context, container)
            ACTION_DONE -> GymFlow.act(context, container) {
                it.logAnnounced(intent.getStringExtra(EXTRA_EXERCISE), intent.getIntExtra(EXTRA_RANK, -1), container.clock.millis())
            }
            ACTION_MORE -> GymFlow.act(context, container) { it.adjustRest(MORE_SECONDS) }
            ACTION_SKIP -> GymFlow.act(context, container) { it.skipRest() }
        }
    }

    companion object {
        const val ACTION_REST_OVER = "com.timot.coroscoach.GYM_REST_OVER"
        const val ACTION_IDLE = "com.timot.coroscoach.GYM_IDLE"
        const val ACTION_DONE = "com.timot.coroscoach.GYM_SET_DONE"
        const val ACTION_MORE = "com.timot.coroscoach.GYM_REST_MORE"
        const val ACTION_SKIP = "com.timot.coroscoach.GYM_REST_SKIP"

        /** Série annoncée : nom de l'exercice, et nombre de ses séries déjà faites. */
        const val EXTRA_EXERCISE = "exercise"
        const val EXTRA_RANK = "rank"
        const val MORE_SECONDS = 30
    }
}
