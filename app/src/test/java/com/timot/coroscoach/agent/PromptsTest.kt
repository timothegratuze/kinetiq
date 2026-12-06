package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Consignes envoyées au modèle : alignées sur les outils réellement fournis et sur le correcteur. */
class PromptsTest {

    @Test
    fun `consignes - pas d'outil jamais fourni, correcteur decrit avec ses vrais seuils`() {
        val text = Prompts.instructions(AgentMode.CHAT)
        // updateScheduledWorkout n'est jamais fourni (ToolScope.NEVER) ; analyzeActivityDetail est masqué.
        assertFalse(text.contains("update…"))
        assertFalse(text.contains("seulement modifier son contenu"))
        assertFalse(text.contains("analyzeActivityDetail"))
        // Le correcteur ne bloque pas tout ce qu'on lui prêtait : plus de « le correcteur le bloque » sans nuance.
        assertFalse(text.contains("le correcteur le bloque"))
        assertTrue(text.contains("## Correcteur de l'app"))
        assertTrue(text, text.contains("sortie de plus de 10 % au-dessus de la plus longue des 30 derniers jours"))
        // Ratio de charge et hausse de volume : signalés seulement (choix de l'athlète du 02/12/2026).
        assertTrue(text, text.contains("au-dessus de la moyenne des 3 précédentes (au-delà de 20 % : hausse brutale, à justifier)"))
        assertTrue(text, text.contains("à 1,3 fois la moyenne des 4 dernières ou plus (au-delà de 1,5 : hausse brutale)"))
        assertTrue(text, text.contains("de plus de 15 % plus rapide que le seuil"))
        assertTrue(text, text.contains("à moins de 6 jours d'une course A ou de 3 jours d'une course B (haut du corps libre)"))
        assertTrue(text, text.contains("muscu jambes la veille d'une séance clé ;"))
        assertTrue(text, text.contains("« Argon » désigne le modèle approfondi"))
    }

    @Test
    fun `bilan hebdo - recommandations en tete, enregistrement en dernier`() {
        val text = Prompts.instructions(AgentMode.WEEKLY)
        val recos = text.indexOf("1. Recommandations pour la semaine prochaine")
        val save = text.indexOf("enregistre le bilan complet avec `save_weekly_summary`")
        assertTrue(text, recos > 0 && save > recos)
        assertFalse(text.contains("Argon reçoit"))
    }

    @Test
    fun `modele approfondi - ses seuls outils, un seul format pour une reorganisation`() {
        // Le modèle approfondi n'a ni load_coros_write_tools ni consult_deep_model : ses consignes ne les citent pas.
        listOf(AgentMode.PLAN, AgentMode.RACE, AgentMode.CHAT).forEach { mode ->
            val deep = Prompts.instructions(mode, deepPhase = true)
            assertFalse(mode.name, deep.contains(Prompts.LOAD_WRITE_TOOLS))
            assertFalse(mode.name, deep.contains(Prompts.CONSULT_DEEP))
            assertTrue(mode.name, deep.contains("c'est toi, consulté pour concevoir"))
        }
        // Le modèle principal garde le protocole complet.
        val main = Prompts.instructions(AgentMode.CHAT)
        assertTrue(main.contains(Prompts.LOAD_WRITE_TOOLS) && main.contains(Prompts.CONSULT_DEEP))
        // Réorganisation (discussion libre) : le bloc du modèle approfondi remplace celui du mode.
        val reorg = Prompts.instructions(AgentMode.CHAT, deepPhase = true)
        assertFalse(reorg.contains("Discussion libre : réponds aux questions"))
        assertTrue(reorg.contains("Tu es le modèle approfondi consulté pour réorganiser le plan"))
    }

    @Test
    fun `consultation du modele approfondi - fournie seulement en discussion, preparation et briefing`() {
        assertEquals(
            setOf(AgentMode.CHAT, AgentMode.PLAN, AgentMode.RACE),
            AgentMode.entries.filter(ToolScope::allowsDeep).toSet(),
        )
    }

    @Test
    fun `contexte joint a la demande transmise au modele approfondi - pas presentee comme l'athlete`() {
        val digest = Prompts.withContext("Date : mardi.", "${Prompts.DIGEST_PREFIX} Brief de l'app :\nSemaine du 7/12.")
        assertTrue(digest, digest.contains(Prompts.CONTEXT_END_DIGEST + "\n" + Prompts.DIGEST_PREFIX))
        assertFalse(digest, digest.contains(Prompts.CONTEXT_END))
        val athlete = Prompts.withContext("Date : mardi.", "Je peux courir demain ?")
        assertTrue(athlete, athlete.endsWith(Prompts.CONTEXT_END + "\nJe peux courir demain ?"))
    }

    @Test
    fun `consignes par mode - version courte au check-in et au debrief, sections selon les outils fournis`() {
        val chat = Prompts.instructions(AgentMode.CHAT)
        listOf(AgentMode.CHECKIN, AgentMode.DEBRIEF).forEach { mode ->
            val light = Prompts.instructions(mode)
            assertTrue("${mode.name} ${light.length} / ${chat.length}", light.length < chat.length * 0.9)
            // Gardé : arbitrage hybride, RPE, placement natation, correcteur.
            assertTrue(mode.name, light.contains("- Ordre et placement : la muscu jambes lourde"))
            assertTrue(mode.name, light.contains("- RPE (échelle en répétitions en réserve"))
            assertTrue(mode.name, light.contains("## Correcteur de l'app"))
            // Retiré : littérature longue, prédictions, historique des courses.
            assertFalse(mode.name, light.contains("Schoenfeld 2017"))
            assertFalse(mode.name, light.contains("- Prédictions de temps"))
            assertFalse(mode.name, light.contains("- Historique des courses"))
        }
        // Bilan du mois : aucun outil d'écriture ni de profil, donc ni procédure d'écriture, ni correcteur, ni profil.
        val monthly = Prompts.instructions(AgentMode.MONTHLY)
        assertFalse(monthly.contains("## Modifier le programme COROS"))
        assertFalse(monthly.contains("## Correcteur de l'app"))
        assertFalse(monthly.contains("update_athlete_profile"))
        // Débrief : pas d'outil d'hydratation ni d'étiquetage muscu, pas leurs consignes.
        val debrief = Prompts.instructions(AgentMode.DEBRIEF)
        assertFalse(debrief.contains("estimate_hydration avec la température"))
        assertFalse(debrief.contains("## Séances de muscu libres"))
        // Santé du jour : consigne de lecture là où la section est jointe.
        assertTrue(Prompts.instructions(AgentMode.CHECKIN).contains("« Santé du jour »"))
        assertFalse(Prompts.instructions(AgentMode.WEEKLY).contains("« Santé du jour »"))
    }

    @Test
    fun `version courte - un libelle de puce introuvable echoue`() {
        val section = "## Titre\n- Alpha : a\n- Beta : b"
        assertEquals("## Titre\n- Beta : b", Prompts.only(section, "- Beta"))
        assertEquals("## Titre\n- Alpha : a", Prompts.without(section, "- Beta"))
        assertTrue(runCatching { Prompts.only(section, "- Gamma") }.isFailure)
    }

    @Test
    fun `instantane COROS - sections retirees selon le mode, coupe a la fin d'un enregistrement`() {
        val text = "Instantané du mardi.\n\n### Récupération\nok\n\n### Activités (14 j)\n[{\"a\":1}]\n\n" +
            "### Calendrier (14 prochains jours)\ncal\n\n### Santé du jour (7 j : pas, stress, FC pendant le sommeil)\npas"
        val monthly = ContextSnapshot.without(text, SnapshotSection.excludedFor(AgentMode.MONTHLY))
        assertEquals("Instantané du mardi.\n\n### Récupération\nok", monthly)
        assertEquals(text, ContextSnapshot.without(text, SnapshotSection.excludedFor(AgentMode.CHECKIN)))
        val debrief = ContextSnapshot.without(text, SnapshotSection.excludedFor(AgentMode.DEBRIEF))
        assertTrue(debrief, debrief.contains("### Calendrier") && !debrief.contains("### Activités") && !debrief.contains("### Santé du jour"))

        val body = (1..50).joinToString(",", "[", "]") { "{\"jour\":$it,\"km\":10}" }
        val cut = ContextSnapshot.truncate(body, 200, "querySportRecords")
        val kept = cut.substringBefore("\n[…")
        assertTrue(cut, kept.endsWith("}"))
        assertTrue(cut, cut.endsWith("caractères coupés : appelle querySportRecords pour la suite]"))
        assertEquals("court", ContextSnapshot.truncate("court", 200, "x"))
    }

    @Test
    fun `contexte - reperes de dates au format des donnees`() {
        assertEquals(
            "Repères de dates (les données sont au format AAAA-MM-JJ) : aujourd'hui 2026-12-01 (mardi), hier 2026-11-30 (lundi), " +
                "lundi de cette semaine 2026-11-30, lundi de la semaine précédente 2026-11-23.",
            Prompts.dateMarks(LocalDate.of(2026, 12, 1)),
        )
        val context = Prompts.context(
            now = ZonedDateTime.of(2026, 12, 6, 18, 0, 0, 0, ZoneId.of("Europe/Madrid")),
            profile = null, memories = emptyList(), weeklies = emptyList(), wellness = emptyList(), debriefs = emptyList(), races = emptyList(),
            weather = null, snapshot = null, corosAvailable = false,
        )
        // Un dimanche, « lundi de cette semaine » est le lundi de la semaine qui se termine.
        assertTrue(context, context.contains("aujourd'hui 2026-12-06 (dimanche)") && context.contains("lundi de cette semaine 2026-11-30"))
    }
}
