package com.timot.coroscoach.data

import androidx.room.withTransaction
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.WellnessEntity

/**
 * Écritures du journal du jour sans écrasement : la notification de check-in ne touche que le ressenti, l'écran Journal
 * n'écrit que les champs modifiés à l'écran depuis son ouverture (une réponse donnée entre-temps par la notification
 * est gardée).
 */
object WellnessWrites {
    /** Réponse rapide de la notification : seule la colonne du ressenti change. */
    suspend fun setFeeling(db: CoachDatabase, date: String, feeling: String, now: Long = System.currentTimeMillis()) {
        db.withTransaction {
            if (db.wellness().setFeeling(date, feeling, now) == 0) db.wellness().upsert(WellnessEntity(date = date, feeling = feeling, updatedAt = now))
        }
    }

    /**
     * Enregistrement de l'écran Journal : [base] = journal tel qu'affiché à l'ouverture (null si vide), [edited] = valeurs
     * à l'écran. Renvoie la ligne enregistrée (nouvelle base de l'écran).
     */
    suspend fun saveJournal(db: CoachDatabase, base: WellnessEntity?, edited: WellnessEntity): WellnessEntity =
        db.withTransaction {
            merge(base, edited, db.wellness().get(edited.date)).also { db.wellness().upsert(it) }
        }

    /** Champ par champ : la valeur de l'écran si l'athlète l'a changée, sinon celle de la base (peut-être plus récente). */
    fun merge(base: WellnessEntity?, edited: WellnessEntity, current: WellnessEntity?): WellnessEntity {
        if (current == null) return edited
        val b = base ?: WellnessEntity(date = edited.date)
        fun <T> pick(field: (WellnessEntity) -> T): T = if (field(edited) != field(b)) field(edited) else field(current)
        return WellnessEntity(
            date = edited.date,
            feeling = pick { it.feeling },
            fatigue = pick { it.fatigue },
            soreness = pick { it.soreness },
            stress = pick { it.stress },
            pain = pick { it.pain },
            painNote = pick { it.painNote },
            note = pick { it.note },
            updatedAt = edited.updatedAt,
            habitsLogged = pick { it.habitsLogged },
            caffeineSources = pick { it.caffeineSources },
            caffeineLastHour = pick { it.caffeineLastHour },
            lateMeal = pick { it.lateMeal },
            lateScreens = pick { it.lateScreens },
            alcoholDrinks = pick { it.alcoholDrinks },
        )
    }
}
