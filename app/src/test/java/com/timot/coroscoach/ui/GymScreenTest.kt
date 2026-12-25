package com.timot.coroscoach.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.timot.coroscoach.agent.GymExercise
import com.timot.coroscoach.agent.GymSession
import com.timot.coroscoach.agent.ProgramExercise
import com.timot.coroscoach.agent.SetDone
import com.timot.coroscoach.agent.StrengthPlan
import com.timot.coroscoach.agent.StrengthProgram
import com.timot.coroscoach.testutil.TestClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime

/** Écran de la séance en salle : noter une série, régler charge et repos, finir. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class GymScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2026, 12, 23)
    private val clock = TestClock().apply { set(LocalDateTime.of(2026, 12, 23, 18, 0)) }
    private var session by mutableStateOf(
        GymSession(
            "2026-12-23", clock.millis(), "Jambes",
            listOf(
                GymExercise("Squat", targets = List(2) { SetDone(5, 102.5) }, warmup = listOf(SetDone(6, 40.0), SetDone(6, 82.5)), last = List(3) { SetDone(5, 100.0, 8.0) }, lastDate = "2026-12-18", restSeconds = 180),
                GymExercise("Mollets", targets = listOf(SetDone(12, 60.0)), restSeconds = 90),
            ),
        ),
    )
    private var saved = 0
    private var discarded = 0

    private val steps = mutableListOf<Pair<String, Double?>>()
    private var left = 0

    private fun run(muted: Boolean = false, saving: Boolean = false, stale: Boolean = false) = compose.setContent {
        MaterialTheme {
            GymRun(
                session, clock, today, known = listOf("Fentes", "Squat"), records = emptyList(), muted = muted, saving = saving, error = null, stale = stale,
                onBack = { left++ }, openRecords = {}, onStep = { name, kg -> steps += name to kg; session = session.step(session.current, kg) }, onAct = { session = it(session) }, onDiscard = { discarded++ }, onSave = { saved++ },
            )
        }
    }

    @Test
    fun `serie notee a la charge reglee, repos affiche, RPE en un geste`() {
        run()
        compose.onNodeWithText("Série 1 sur 2").assertIsDisplayed()
        compose.onNodeWithText("Échauffement : 6 rép. à 40 kg, puis 6 à 82,5 kg").assertExists()
        compose.onNodeWithText("Dernière fois (18 déc.) : 3 × 5 × 100 kg à RPE 8").assertExists()
        compose.onNodeWithText("Barre de 20 kg : 20 + 20 + 1,25 kg de chaque côté").assertExists()
        compose.onNodeWithContentDescription("Moins 2,5 kg").performClick()
        compose.onNodeWithText("Série faite : 5 × 100 kg").performClick()
        assertEquals(listOf(SetDone(5, 100.0)), session.exercises[0].done)
        compose.onNodeWithText("3:00").assertIsDisplayed()
        // La série suivante garde la charge choisie.
        compose.onNodeWithText("Série faite : 5 × 100 kg").assertExists()
        compose.onNodeWithContentDescription("RPE 8,5").performScrollTo().performClick()
        assertEquals(8.5, session.exercises[0].done.single().rpe!!, 0.0)
        compose.onNodeWithContentDescription("RPE 8,5").assertIsSelected()
        compose.onNodeWithText("+30 s").performClick()
        compose.onNodeWithText("3:30").assertIsDisplayed()
        compose.onNodeWithText("Annuler la série").performScrollTo().performClick()
        assertEquals(0, session.setsDone)
        assertNull(session.rest)
    }

    @Test
    fun `double appui sur Serie faite - une seule serie`() {
        run()
        compose.onNodeWithText("Série faite : 5 × 102,5 kg").performClick()
        compose.onNodeWithText("Série faite : 5 × 102,5 kg").performClick()
        assertEquals(1, session.setsDone)
        clock.set(LocalDateTime.of(2026, 12, 23, 18, 3))
        compose.onNodeWithText("Série faite : 5 × 102,5 kg").performClick()
        assertEquals(2, session.setsDone)
    }

    @Test
    fun `enregistrement en cours - bilan affiche, plus rien a toucher`() {
        session = session.log(5, 102.5, clock.millis())
        run(saving = true)
        compose.onNodeWithText("Enregistrement…").assertIsNotEnabled()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Supprimer"))
        compose.onNodeWithText("Supprimer").assertIsNotEnabled()
        compose.onNodeWithText("Continuer la séance").assertIsNotEnabled()
    }

    @Test
    fun `repos fini - annonce, et notifications coupees signalees`() {
        session = session.log(5, 102.5, clock.millis() - 185_000)
        run(muted = true)
        compose.onNodeWithText("Repos terminé").assertIsDisplayed()
        compose.onNodeWithText("+0:05").assertIsDisplayed()
        compose.onNodeWithText("Notifications coupées pour KINÉTIQ : la fin du repos ne sonnera pas.").assertExists()
    }

    // Un champ de texte dans un dialogue tourne en boucle sous Robolectric : seule la lecture de la saisie est testée ici.
    @Test
    fun `saisie au clavier - virgule acceptee, valeur impossible refusee`() {
        assertEquals(97.5, typedKg(" 97,5 ")!!, 0.0)
        assertEquals(0.0, typedKg("")!!, 0.0)
        listOf("900", "-5", "abc", "NaN").forEach { assertNull(it, typedKg(it)) }
        assertEquals(6, typedReps("6"))
        listOf("", "0", "101", "5,5").forEach { assertNull(it, typedReps(it)) }
    }

    @Test
    fun `seance terminee - bilan puis enregistrement`() {
        session = session.log(5, 102.5, clock.millis()).log(5, 102.5, clock.millis()).log(12, 60.0, clock.millis())
        run()
        compose.onNodeWithText("Voir le bilan").performClick()
        compose.onNodeWithText("2 × 5 × 102,5 kg").assertExists()
        compose.onNodeWithText("Enregistrer la séance").performClick()
        assertEquals(1, saved)
    }

    @Test
    fun `bilan - ouvert en haut, rien ne bouge sous le doigt en notant le RPE`() {
        session = session.copy(exercises = session.exercises + List(6) { GymExercise("Machine $it", done = listOf(SetDone(10, 40.0, 8.0))) }).log(5, 102.5, clock.millis()).log(5, 102.5, clock.millis())
        run()
        scrollTo("Mes records")
        compose.onNodeWithText("Terminer").performClick()
        compose.onNodeWithText("Tonnage").assertIsDisplayed()
        val chip = compose.onNodeWithContentDescription("RPE 8, Squat").performScrollTo()
        val before = chip.getUnclippedBoundsInRoot()
        chip.performClick()
        assertEquals(8.0, session.exercises[0].done.last().rpe!!, 0.0)
        assertEquals(before, chip.getUnclippedBoundsInRoot())
        // Un autre choix reste possible.
        compose.onNodeWithContentDescription("RPE 9, Squat").performClick()
        assertEquals(9.0, session.exercises[0].done.last().rpe!!, 0.0)
    }

    @Test
    fun `pas de charge choisi - la charge et les repetitions deja reglees restent`() {
        session = session.copy(exercises = listOf(GymExercise("Leg curl")))
        run()
        repeat(3) { compose.onNodeWithContentDescription("Plus 1 kg").performClick() }
        repeat(2) { compose.onNodeWithContentDescription("Une répétition de plus").performClick() }
        compose.onNodeWithText("Série faite : 10 × 3 kg").assertExists()
        session = session.step(0, 5.0)
        compose.waitForIdle()
        compose.onNodeWithText("Série faite : 10 × 3 kg").assertExists()
        // Noter le RPE de la série d'avant n'efface pas non plus ce qui est réglé pour la suivante.
        session = session.log(10, 40.0, clock.millis())
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Une répétition de plus").performClick()
        session = session.rate(9.0)
        compose.waitForIdle()
        compose.onNodeWithText("Série faite : 11 × 40 kg").assertExists()
    }

    @Test
    fun `au poids du corps, une repetition - plus rien a retirer`() {
        session = session.copy(exercises = listOf(GymExercise("Tractions", targets = listOf(SetDone(1, 0.0)))))
        run()
        compose.onNodeWithContentDescription("Une répétition de moins").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Moins de charge").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Plus 1 kg").assertIsEnabled()
    }

    @Test
    fun `terminer sans serie - rien a enregistrer, suppression confirmee`() {
        run()
        compose.onNodeWithText("Terminer").performClick()
        compose.onNodeWithText("Enregistrer la séance").assertIsNotEnabled()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Supprimer"))
        compose.onNodeWithText("Supprimer").performClick()
        assertEquals(0, discarded)
        compose.onNodeWithText("Aucune série n'a été notée.").assertExists()
        compose.onNodeWithText("Annuler").performClick()
        assertEquals(0, discarded)
    }

    @Test
    fun `exercice jamais fait - serie a regler, sans objectif invente`() {
        session = session.add("Fentes", emptyList())
        run()
        compose.onNodeWithText("Série 1").assertExists()
        compose.onNodeWithText("Poids du corps").assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Retirer cet exercice"))
        compose.onNodeWithText("Retirer cet exercice").performClick()
        assertEquals(listOf("Squat", "Mollets"), session.exercises.map { it.name })
    }

    private val legs = StrengthProgram(4, "Jambes", listOf(ProgramExercise("Squat", 2), ProgramExercise("Mollets", 1), ProgramExercise("Fentes", 3)))

    private fun scrollTo(text: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    @Test
    fun `exercice prevu saute aujourd'hui - la seance finit sans lui, il reste dans la seance type`() {
        session = session.copy(program = legs)
        run()
        scrollTo("Sauter aujourd'hui")
        compose.onNodeWithText("Sauter aujourd'hui").performClick()
        compose.onNodeWithText("pas aujourd'hui").assertExists()
        compose.onNodeWithText("Série faite : 12 × 60 kg").performClick()
        compose.onNodeWithText("Voir le bilan").performClick()
        // Le RPE manquant est demandé une fois, au bilan, et reste corrigeable.
        scrollTo("RPE de ta série la plus dure : il décide de ta prochaine charge.")
        compose.onNodeWithContentDescription("RPE 8, Mollets").performClick()
        assertEquals(8.0, session.exercises[1].done.single().rpe!!, 0.0)
        compose.onNodeWithContentDescription("RPE 8, Mollets").assertIsSelected()
        compose.onNodeWithContentDescription("RPE 9, Mollets").performClick()
        assertEquals(9.0, session.exercises[1].done.single().rpe!!, 0.0)
        // Rien n'est changé à la séance type sans un interrupteur.
        scrollTo("Retirer Fentes")
        compose.onNodeWithText("Sans rien activer, « Jambes » reste comme avant.").assertExists()
        assertEquals(legs.exercises, session.programToKeep()!!.exercises)
        compose.onNodeWithContentDescription("Retirer Fentes").performClick()
        assertEquals(listOf("Squat", "Mollets"), session.programToKeep()!!.exercises.map { it.name })
    }

    @Test
    fun `seance pas encore enregistree comme seance type - gardee sauf refus`() {
        session = session.copy(program = legs.copy(id = 0), keep = true).log(5, 102.5, clock.millis())
        run()
        compose.onNodeWithText("Terminer").performClick()
        scrollTo("Garder comme séance type")
        compose.onNodeWithContentDescription("Garder comme séance type").performClick()
        assertNull(session.programToKeep())
        compose.onNodeWithText("Retirer Fentes").assertDoesNotExist()
    }

    @Test
    fun `pas de la machine - choisi une fois, la charge du jour et les boutons le suivent`() {
        session = GymSession("2026-12-23", clock.millis(), "Jambes", listOf(GymExercise("Presse à cuisses", targets = List(3) { SetDone(10, 62.5) }, last = List(3) { SetDone(10, 60.0, 8.0) })))
        run()
        compose.onNodeWithText("Série faite : 10 × 62,5 kg").assertExists()
        scrollTo("Par pas de 2,5 kg")
        compose.onNodeWithText("Par pas de 2,5 kg").performClick()
        compose.onNodeWithText("5 kg").performClick()
        assertEquals(listOf<Pair<String, Double?>>("Presse à cuisses" to 5.0), steps)
        compose.onNodeWithText("Série faite : 10 × 65 kg").assertExists()
        compose.onNodeWithContentDescription("Moins 5 kg").performScrollTo().performClick()
        compose.onNodeWithText("Série faite : 10 × 60 kg").assertExists()
    }

    @Test
    fun `seance oubliee un autre jour - bilan d'office, a enregistrer ou a supprimer`() {
        session = session.log(5, 102.5, clock.millis())
        clock.set(LocalDateTime.of(2026, 12, 26, 9, 0))
        run(stale = true)
        compose.onNodeWithText("Séance du 23 déc. jamais enregistrée. Enregistre-la à sa date, ou supprime-la.").assertIsDisplayed()
        compose.onNodeWithText("Continuer la séance").assertDoesNotExist()
        compose.onNodeWithText("0 min").assertExists()
        compose.onNodeWithText("Enregistrer la séance").performClick()
        assertEquals(1, saved)
        compose.onNodeWithContentDescription("Retour").performClick()
        assertEquals(1, left)
    }

    @Test
    fun `exercice fini sans RPE - la question dit a quoi il sert`() {
        session = session.log(5, 102.5, clock.millis()).log(5, 102.5, clock.millis())
        run()
        compose.onNodeWithText("Exercice terminé : ce RPE décide de ta prochaine charge. 10 = plus aucune répétition possible, 8 = deux en réserve.").assertExists()
        compose.onNodeWithContentDescription("RPE 8").performScrollTo().performClick()
        compose.onNodeWithText("RPE : 10 = plus aucune répétition possible, 8 = deux en réserve.").assertExists()
    }

    @Test
    fun `avant la seance - seance type modifiee, exercice jamais fait, derniere fois allegee`() {
        val done = StrengthPlan.Item("Squat", List(4) { SetDone(5, 102.5) }, List(4) { SetDone(5, 100.0, 8.0) }, today.minusDays(14), emptyList(), 120, later = true)
        val new = StrengthPlan.Item("Hip thrust", emptyList(), emptyList(), null, emptyList(), 60, count = 3)
        val day = StrengthPlan.Day(listOf(StrengthPlan.Proposal("Jambes", today.minusDays(7), listOf(done, new), emptyList(), legs)), emptyList(), 0, 2)
        val edited = mutableListOf<StrengthProgram>()
        compose.setContent { MaterialTheme { GymStartContent(day, today, onBack = {}, openEntry = {}, onEdit = { edited += it }, onStart = {}) } }
        compose.onNodeWithText("Séance type, 7 séries. Dernière fois le 16 décembre.\nMuscu cette semaine : 0 sur 2 visées.").assertExists()
        compose.onNodeWithText("Séance de référence (9 déc.) : 4 × 5 × 100 kg à RPE 8").assertExists()
        compose.onNodeWithText("3 séries, charge à choisir").assertExists()
        scrollTo("Modifier la séance type")
        compose.onNodeWithText("Modifier la séance type").performClick()
        scrollTo("Créer une séance type")
        compose.onNodeWithText("Créer une séance type").performClick()
        assertEquals(listOf(legs, StrengthProgram(title = "", exercises = emptyList())), edited)
    }

    @Test
    fun `avant la seance - proposition, choix d'une autre et seance libre`() {
        val item = StrengthPlan.Item("Squat", List(3) { SetDone(5, 102.5) }, List(3) { SetDone(5, 100.0, 8.0) }, today.minusDays(5), emptyList(), 180)
        val day = StrengthPlan.Day(
            listOf(
                StrengthPlan.Proposal("Jambes", today.minusDays(5), listOf(item), emptyList()),
                StrengthPlan.Proposal("Haut du corps", today.minusDays(2), listOf(item.copy(name = "Tractions")), listOf("Une remarque.")),
            ),
            listOf("Semaine de récup : allège."), doneThisWeek = 1, target = 2,
        )
        val started = mutableListOf<String?>()
        var first by mutableStateOf<String?>(null)
        compose.setContent { MaterialTheme { GymStartContent(day, today, onBack = {}, openEntry = {}, first = first, onStart = { started += it?.title }) } }
        compose.onNodeWithText("Semaine de récup : allège.").assertIsDisplayed()
        compose.onNodeWithText("3 × 5 × 102,5 kg").assertExists()
        compose.onNodeWithText("Commencer").performClick()
        compose.onNodeWithText("Haut du corps · 21 déc.").performClick()
        compose.onNodeWithText("Une remarque.").assertExists()
        compose.onNodeWithText("Commencer").performClick()
        compose.onNodeWithText("Séance libre").performClick()
        assertEquals(listOf("Jambes", "Haut du corps", null), started)
        // Retour de l'éditeur : la séance qui vient d'être modifiée, puis de nouveau au choix.
        first = "Jambes"
        compose.onNodeWithText("Une remarque.").assertDoesNotExist()
        first = "Haut du corps"
        compose.onNodeWithText("Une remarque.").assertExists()
        compose.onNodeWithText("Jambes · 18 déc.").performClick()
        compose.onNodeWithText("Une remarque.").assertDoesNotExist()
    }

    @Test
    fun `aucune seance connue - le dit et laisse commencer`() {
        val started = mutableListOf<String?>()
        compose.setContent {
            MaterialTheme { GymStartContent(StrengthPlan.Day(emptyList(), emptyList(), 0, 2), today, onBack = {}, openEntry = {}, onStart = { started += it?.title }) }
        }
        compose.onNodeWithText("Pas de séance à proposer").assertIsDisplayed()
        compose.onNodeWithText("Commencer une séance libre").performClick()
        assertEquals(listOf<String?>(null), started)
    }

    @Test
    fun `textes - series regroupees, minuteur, pas de charge`() {
        assertEquals("1 × 5 × 60 kg, 3 × 5 × 100 kg", setsLine(listOf(SetDone(5, 60.0)) + List(3) { SetDone(5, 100.0) }))
        assertEquals("5 × 60 kg", setsLine(listOf(SetDone(5, 60.0))))
        assertEquals("13, 12, 12 rép. à 60 kg", setsLine(listOf(SetDone(13, 60.0), SetDone(12, 60.0), SetDone(12, 60.0))))
        assertEquals("8, 8, 7 rép. au poids du corps", setsLine(listOf(SetDone(8, 0.0), SetDone(8, 0.0), SetDone(7, 0.0))))
        assertEquals("3 × 8 rép. au poids du corps", setsLine(List(3) { SetDone(8, 0.0) }))
        assertEquals("2:05", clockText(124_001))
        assertEquals("0:00", clockText(-5))
        assertEquals(2.5, kgStep(20.0, up = true), 0.0)
        assertEquals(1.0, kgStep(20.0, up = false), 0.0)
        assertEquals(listOf(65.0, 60.0), listOf(nudged(62.5, true, 5.0, 60.0), nudged(62.5, false, 5.0, 60.0)))
        assertEquals(listOf(65.0, 55.0), listOf(nudged(60.0, true, 5.0, 60.0), nudged(60.0, false, 5.0, 60.0)))
        // Pile de machine décalée (7, 12, 17 kg) : les crans partent d'une charge déjà faite.
        assertEquals(listOf(17.0, 7.0, 0.0), listOf(nudged(12.0, true, 5.0, 12.0), nudged(12.0, false, 5.0, 12.0), nudged(2.0, false, 5.0, 12.0)))
        assertEquals(listOf(22.5, 19.0, 0.0), listOf(nudged(20.0, true, null, null), nudged(20.0, false, null, null), nudged(0.0, false, null, null)))
        assertEquals("Barre de 20 kg à vide", platesLine(20.0))
        assertNull(platesLine(12.0))
    }
}
