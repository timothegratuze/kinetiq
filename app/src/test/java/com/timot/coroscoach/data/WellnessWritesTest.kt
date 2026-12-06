package com.timot.coroscoach.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.WellnessEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Journal du jour : la notification et l'écran Journal ne s'écrasent plus. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WellnessWritesTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val today = "2026-10-19"

    @After
    fun tearDown() = db.close()

    @Test
    fun `ressenti par notification puis journal enregistre, les deux sont gardes`() = runBlocking {
        // Journal ouvert vide, puis réponse « En forme » depuis la notification pendant la saisie.
        val base: WellnessEntity? = null
        WellnessWrites.setFeeling(db, today, Feeling.GOOD)
        val saved = WellnessWrites.saveJournal(db, base, WellnessEntity(date = today, fatigue = 2, soreness = 2))
        val row = db.wellness().get(today)!!
        assertEquals(listOf<Any?>(Feeling.GOOD, 2, 2), listOf(row.feeling, row.fatigue, row.soreness))
        assertEquals(row, saved)
    }

    @Test
    fun `reponse de notification sur un journal deja saisi, seul le ressenti change`() = runBlocking {
        db.wellness().upsert(WellnessEntity(date = today, fatigue = 3, note = "jambes lourdes", lateMeal = true))
        WellnessWrites.setFeeling(db, today, Feeling.OK)
        val row = db.wellness().get(today)!!
        assertEquals(listOf<Any?>(Feeling.OK, 3, "jambes lourdes", true), listOf(row.feeling, row.fatigue, row.note, row.lateMeal))
    }

    @Test
    fun `choix fait a l'ecran, il l'emporte`() = runBlocking {
        val base = WellnessEntity(date = today, fatigue = 2).also { db.wellness().upsert(it) }
        WellnessWrites.setFeeling(db, today, Feeling.GOOD)
        WellnessWrites.saveJournal(db, base, base.copy(feeling = Feeling.BAD, pain = true, painNote = "mollet"))
        val row = db.wellness().get(today)!!
        assertEquals(listOf<Any?>(Feeling.BAD, true, "mollet", 2), listOf(row.feeling, row.pain, row.painNote, row.fatigue))
    }
}
