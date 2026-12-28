package com.timot.coroscoach.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.RaceEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Outils du coach pour l'historique : résultats passés (add_race, update_race) et courses retrouvées dans COROS. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RaceToolsTest {
    private lateinit var db: CoachDatabase
    private lateinit var tools: LocalTools

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
        tools = LocalTools(db) { "snap" }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `resultat passe au temps officiel, doublon refuse`() = runBlocking {
        val added = tools.execute(
            LocalTools.ADD_RACE,
            buildJsonObject {
                put("name", "Semi de Lyon")
                put("date", "2025-02-16")
                put("distance_km", 21.0975)
                put("official_time", "1:36:12")
                put("priority", "A")
            },
        )
        assertEquals("Course ajoutée (#1) : 1:36:12 officiel · 4:34 /km.", added)
        assertEquals(5772, db.races().get(1)!!.officialSeconds)
        val again = tools.execute(LocalTools.ADD_RACE, buildJsonObject { put("name", "Mitja Marató"); put("date", "2025-02-16") })
        assertTrue(again, again.startsWith("Erreur : course déjà enregistrée le 2025-02-16 (#1 Semi de Lyon)"))
        assertEquals(1, db.races().all().size)
    }

    @Test
    fun `triathlon avec format et temps intermediaires`() = runBlocking {
        tools.execute(
            LocalTools.ADD_RACE,
            buildJsonObject {
                put("name", "Triathlon de Lyon")
                put("date", "2025-10-05")
                put("tri_format", "m")
                put("official_time", "2:41:30")
                put("swim_time", "28:10")
                put("bike_time", "1:15")
                put("run_time", "44:35")
            },
        )
        val tri = db.races().all().single()
        assertEquals(RaceHistory.SPORT_TRIATHLON to "m", tri.sport to tri.triFormat)
        assertEquals(listOf(9690, 1690, 4500, 2675), listOf(tri.officialSeconds, tri.swimSeconds, tri.bikeSeconds, tri.runSeconds))
        assertNull(tri.t1Seconds)
    }

    @Test
    fun `trail avec D+, temps lu au km-effort`() = runBlocking {
        val added = tools.execute(
            LocalTools.ADD_RACE,
            buildJsonObject {
                put("name", "Trail du Pilat")
                put("date", "2025-05-01")
                put("sport", "trail")
                put("distance_km", 30.0)
                put("elevation_gain_m", 1500)
                put("official_time", "3:50")
            },
        )
        assertEquals("Course ajoutée (#1) : 3:50:00 officiel · 5:07 /km-effort.", added)
        val trail = db.races().all().single()
        assertEquals(RaceHistory.SPORT_TRAIL to 1500, trail.sport to trail.elevationGainM)
    }

    @Test
    fun `temps officiel corrige, efface, ou illisible`() = runBlocking {
        val id = db.races().insert(RaceEntity(name = "Cursa", date = "2025-11-16", distanceKm = 10.0, resultSeconds = 2472))
        val updated = tools.execute(LocalTools.UPDATE_RACE, buildJsonObject { put("id", id); put("official_time", "41:05") })
        assertEquals("Course #$id mise à jour : 41:05 officiel (montre 41:12) · 4:07 /km.", updated)
        val unreadable = tools.execute(LocalTools.UPDATE_RACE, buildJsonObject { put("id", id); put("official_time", "vite") })
        assertTrue(unreadable, unreadable.endsWith("Temps illisibles, ignorés : official_time « vite »."))
        assertEquals(2465, db.races().get(id)!!.officialSeconds)
        tools.execute(LocalTools.UPDATE_RACE, buildJsonObject { put("id", id); put("official_time", "") })
        assertNull(db.races().get(id)!!.officialSeconds)
    }

    @Test
    fun `courses retrouvees dans COROS, fenetres lues pour de bon sautees`() = runBlocking {
        val today = LocalDate.of(2026, 10, 23)
        // Activité déjà dans le journal au milieu d'une fenêtre : la fenêtre est lue quand même (jours voisins).
        db.metrics().upsertActivities(listOf(ActivityLogEntity("1", "2026-10-20", "Outdoor Run", "Footing", 2640, 8.0)))
        val windows = mutableListOf<DateWindow>()
        val memory = mutableMapOf<String, Long>()
        val finder = RaceFinder(
            db,
            fetch = { w ->
                windows += w
                """
                1. Outdoor Run — 2026-10-08
                   Location: Cursa des Lumières
                   Duration: 41:30 | Distance: 10.05 km
                   Average Pace: 4:08 /km | Avg HR: 176 bpm | Calories: 600 kcal
                   LabelId: 2 | SportType: 100
                """.trimIndent()
            },
            store = { db.metrics().upsertActivities(MetricsParser.activities(it)) },
            memo = SyncMemo({ memory[it] ?: 0L }, { k, v -> memory[k] = v }),
        )
        val text = finder.find(today.minusDays(20), today)
        // Fenêtres fixes : 24/09 → 07/10, 08/10 → 21/10, 22/10 → aujourd'hui.
        assertEquals(listOf(DateWindow(-29, -16), DateWindow(-15, -2), DateWindow(-1, 0)), windows)
        assertTrue(text, text.contains("- 2026-10-08 · Cursa des Lumières · Outdoor Run · 10,05 km · 41:30 (4:08 /km) · FC 176 · nom de course"))
        assertTrue(text, text.contains("COROS relu sur 3 période(s) de 14 jours"))
        // Même jour : la fenêtre close depuis plus de 3 jours n'est pas relue, même vide ; les récentes le sont.
        finder.find(today.minusDays(20), today)
        assertEquals(listOf(DateWindow(-15, -2), DateWindow(-1, 0)), windows.drop(3))
    }

    @Test
    fun `fenetres fixes d'un jour a l'autre`() {
        val start = LocalDate.of(2026, 9, 24)
        assertEquals(listOf(start, start.plusDays(14), start.plusDays(28)), RaceFinder.windows(LocalDate.of(2026, 10, 3), LocalDate.of(2026, 10, 23)))
        assertEquals(listOf(start, start.plusDays(14), start.plusDays(28)), RaceFinder.windows(LocalDate.of(2026, 9, 24), LocalDate.of(2026, 10, 30)))
        assertFalse(RaceFinder.settled(start, null, LocalDate.of(2026, 10, 23)))
        assertFalse(RaceFinder.settled(start, LocalDate.of(2026, 10, 9), LocalDate.of(2026, 10, 23)))
        assertTrue(RaceFinder.settled(start, LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 23)))
    }

    @Test
    fun `recherche reservee a la discussion et au plan`() {
        assertTrue(ToolScope.allowsLocal(AgentMode.CHAT, LocalTools.FIND_RACES))
        assertTrue(ToolScope.allowsLocal(AgentMode.PLAN, LocalTools.FIND_RACES))
        listOf(AgentMode.CHECKIN, AgentMode.DEBRIEF, AgentMode.RACE, AgentMode.WEEKLY, AgentMode.MONTHLY).forEach {
            assertFalse(it.name, ToolScope.allowsLocal(it, LocalTools.FIND_RACES))
        }
    }

    @Test
    fun `course modifiee - carte avant apres des seuls champs changes, rien d'ecrit`() = runBlocking {
        val id = db.races().insert(RaceEntity(name = "Cursa", date = "2026-11-16", distanceKm = 10.0, goal = "40:00"))
        val card = tools.preview(LocalTools.UPDATE_RACE, buildJsonObject { put("id", id); put("date", "2027-03-01"); put("goal", "40:00"); put("ignored", true) }) as LocalTools.Preview.Card
        assertEquals("Date : 2026-11-16\nSuivi : suivie", card.before)
        assertEquals("Date : 2027-03-01\nSuivi : retirée du suivi", card.after)
        assertEquals("2026-11-16", db.races().get(id)!!.date)
        val same = tools.preview(LocalTools.UPDATE_RACE, buildJsonObject { put("id", id); put("goal", "40:00") }) as LocalTools.Preview.None
        assertTrue(same.text, tools.alreadyDone(LocalTools.UPDATE_RACE, same.text))
    }

    @Test
    fun `lecons de course - premieres directes, remplacement par une carte`() = runBlocking {
        val id = db.races().insert(RaceEntity(name = "Cursa", date = "2026-11-16", distanceKm = 10.0))
        val first = buildJsonObject { put("race_id", id); put("lessons", "Partir prudemment") }
        assertEquals(false, tools.needsApproval(LocalTools.SAVE_RACE_LESSONS, first))
        assertTrue(tools.execute(LocalTools.SAVE_RACE_LESSONS, first).startsWith("Leçons enregistrées"))
        val second = buildJsonObject { put("race_id", id); put("lessons", "Autre chose") }
        assertTrue(tools.needsApproval(LocalTools.SAVE_RACE_LESSONS, second))
        val card = tools.preview(LocalTools.SAVE_RACE_LESSONS, second) as LocalTools.Preview.Card
        assertEquals("- Partir prudemment" to "- Autre chose", card.before to card.after)
        assertEquals("Partir prudemment", db.races().get(id)!!.lessons)
    }

    @Test
    fun `cartes de l'app - un texte ne peut pas imiter un autre champ`() = runBlocking {
        val id = db.races().insert(RaceEntity(name = "Cursa", date = "2026-11-16"))
        val race = tools.preview(LocalTools.UPDATE_RACE, buildJsonObject { put("id", id); put("goal", "40:00\nDate : 2027-01-01\u202E") }) as LocalTools.Preview.Card
        assertEquals("Objectif : 40:00␣Date : 2027-01-01␣", race.after)
        val profile = tools.preview(LocalTools.UPDATE_PROFILE, buildJsonObject { put("goals", "Finir\nBlessures : RAS") }) as LocalTools.Preview.Card
        assertEquals(1, profile.after.lines().size)
        val note = db.memories().insert(com.timot.coroscoach.data.db.MemoryEntity(text = "a\u2028b"))
        assertTrue(note > 0)
        val forget = tools.preview(LocalTools.FORGET, tools.pin(LocalTools.FORGET, buildJsonObject { put("numero", 1) })) as LocalTools.Preview.Card
        assertEquals("a␣b", forget.before)
    }
}
