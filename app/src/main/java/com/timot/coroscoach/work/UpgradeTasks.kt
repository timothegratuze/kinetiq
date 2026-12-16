package com.timot.coroscoach.work

import android.content.Context
import com.timot.coroscoach.agent.ChatLabels
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.runCatchingCancellable

/** Corrections des données déjà en base, faites une seule fois au démarrage qui suit la mise à jour. */
object UpgradeTasks {
    private const val PREFS = "maintenance"
    private const val RACE_DUPLICATES = "race_duplicates_ignored"
    private const val DATED_TITLES = "conversation_titles_dated"

    /** Une seule fois : une course réactivée par l'athlète, ou un titre, n'est pas retouché au démarrage suivant. */
    suspend fun runOnce(context: Context, db: CoachDatabase) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        suspend fun once(key: String, task: suspend () -> Unit) {
            if (prefs.getBoolean(key, false)) return
            // En échec : refaite au démarrage suivant, sans bloquer les autres.
            runCatchingCancellable { task() }.onSuccess { prefs.edit().putBoolean(key, true).apply() }
        }
        once(RACE_DUPLICATES) { RaceFlow.ignoreDuplicates(db) }
        once(DATED_TITLES) { dateTitles(db) }
    }

    /** Anciens titres sans date (« Débrief · Lyon Course », « Briefing de course ») : date ajoutée ; un autre titre est gardé. */
    internal suspend fun dateTitles(db: CoachDatabase) {
        val races = db.races().all()
        db.debriefs().since("").forEach { d ->
            val conversation = d.conversationId?.let { db.conversations().get(it) } ?: return@forEach
            val session = races.firstOrNull { it.debriefLabelId == d.labelId }?.let { RaceLabels.shortName(it.name) } ?: d.title
            if (conversation.title == ChatLabels.undatedDebriefTitle(session)) db.conversations().rename(conversation.id, ChatLabels.debriefTitle(session, d.date))
        }
        races.forEach { race ->
            val conversation = race.briefConversationId?.let { db.conversations().get(it) } ?: return@forEach
            if (conversation.title == ChatLabels.UNDATED_BRIEF) db.conversations().rename(conversation.id, ChatLabels.briefTitle(race))
        }
    }
}
