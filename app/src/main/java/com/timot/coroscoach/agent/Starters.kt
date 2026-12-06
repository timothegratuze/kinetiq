package com.timot.coroscoach.agent

import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.AthleteProfileEntity

/**
 * Lanceurs des boutons de l'accueil (Analyse IA, Bilan hebdo, Bilan du mois, Créer un plan) : ce que fait l'action en deux
 * mots, le détail (ⓘ), et un message prérempli à compléter. Une ligne contient au plus un champ `{clé}` ;
 * une ligne dont le champ facultatif est vide disparaît du message.
 */
object Starters {
    data class Blank(
        val key: String,
        val label: String,
        val required: Boolean,
        val hint: String = "",
        val prefill: (AthleteProfileEntity?) -> String = { "" },
    )

    data class Starter(
        val mode: AgentMode,
        val button: String,
        /** Ce que fait l'action, en deux mots. */
        val summary: String,
        val tagline: String,
        val lines: List<String>,
        val blanks: List<Blank>,
        val details: (Settings) -> String,
    )

    // Accolade fermante échappée : la regex ICU d'Android la refuse sinon (la JVM l'accepte).
    private val FIELD = Regex("""\{(\w+)\}""")

    val CHECKIN = Starter(
        mode = AgentMode.CHECKIN,
        button = "Analyse IA",
        summary = "Forme du jour",
        tagline = "Nuit, récupération et séance du jour analysées par l'IA.",
        lines = listOf(
            "Fais le point sur ma nuit, ma forme et la séance prévue aujourd'hui.",
            "Ressenti du jour : {feeling}",
        ),
        blanks = listOf(Blank("feeling", "Ressenti, douleur, contrainte du jour", required = false, hint = "facultatif, ex. jambes lourdes, peu de temps ce soir")),
        details = { s ->
            """
            Le coach lit dans COROS ta nuit (sommeil, VFC, FC repos), ta récupération et ta charge, ton ressenti du jour et la météo, puis dit si la séance prévue reste adaptée.
            Si besoin, il propose un ajustement sous forme de carte à valider : rien ne change dans COROS sans ton accord. Il termine par une ou deux questions.
            Si la nuit n'est pas encore dans COROS (montre pas synchronisée, nuit sans montre), le coach le dit et s'appuie sur ton ressenti et les jours précédents : synchronise la montre dans l'app COROS avant d'envoyer si tu peux.
            Modèle léger : ${s.llmLightModel}. ${checkInSchedule(s)}
            """.trimIndent()
        },
    )

    val WEEKLY = Starter(
        mode = AgentMode.WEEKLY,
        button = "Bilan hebdo",
        summary = "Bilan de semaine",
        tagline = "Semaine écoulée analysée, semaine suivante préparée.",
        lines = listOf(
            "Fais le bilan de la semaine écoulée et prépare la semaine prochaine.",
            "Contraintes de la semaine prochaine : {constraints}",
        ),
        blanks = listOf(Blank("constraints", "Contraintes de la semaine prochaine", required = false, hint = "facultatif, ex. déplacement mardi, pas de vélo ce week-end")),
        details = { s ->
            """
            Volume, intensité, charge, respect du plan, sommeil et récupération ; points positifs et points de vigilance.
            Ajustements de la semaine prochaine proposés en cartes à valider. Le bilan est enregistré et réutilisé par le coach dans les échanges suivants.
            Modèle principal : ${s.llmModel}. ${weeklySchedule(s)}
            """.trimIndent()
        },
    )

    val MONTHLY = Starter(
        mode = AgentMode.MONTHLY,
        button = "Bilan du mois",
        summary = "Bilan de cycle",
        tagline = "Le mois ou les 4 dernières semaines en chiffres et en graphiques, puis le cap du cycle suivant.",
        lines = listOf(
            "Fais le bilan de mon dernier cycle et donne-moi le cap du suivant.",
            "Ce que je veux travailler ensuite : {focus}",
        ),
        blanks = listOf(Blank("focus", "Ce que je veux travailler ensuite", required = false, hint = "facultatif, ex. la vitesse, le volume vélo")),
        details = { s ->
            """
            Les chiffres (volume par sport, sortie la plus longue, muscu, charge de séance, VFC, FC repos, sommeil, RPE) et les graphiques sont calculés sur le téléphone, comparés à la période précédente ; le coach les commente sans relire tout l'historique COROS.
            Du 1er au 3 du mois : le mois écoulé ; le reste du mois : les 4 dernières semaines. Ni création ni modification de séance ici : demande-le ensuite si tu le souhaites.
            Modèle principal : ${s.llmModel}. ${monthlySchedule(s)}
            """.trimIndent()
        },
    )

    val PLAN = Starter(
        mode = AgentMode.PLAN,
        button = "Créer un plan",
        summary = "Plan sur mesure",
        tagline = "L'app calcule la charpente selon la distance, le modèle approfondi génère les séances.",
        lines = listOf(
            "Construis-moi un plan d'entraînement complet.",
            "Objectif : {goal}",
            "Date de la course ou de fin du plan : {date}",
            "Séances par semaine et jours disponibles : {availability}",
            "Niveau, records : {level}",
            "Volume actuel : {volume}",
            "Blessures, contraintes : {injuries}",
            "Autres sports à conserver : {sports}",
        ),
        blanks = listOf(
            Blank("goal", "Objectif", required = true, hint = "ex. marathon de Barcelone en 3 h 15") { p -> p?.targetRace?.ifBlank { p.goals }.orEmpty() },
            Blank("date", "Date de la course ou de fin du plan", required = true, hint = "AAAA-MM-JJ") { it?.targetDate.orEmpty() },
            Blank("availability", "Séances par semaine et jours disponibles", required = true, hint = "ex. 5 séances, sortie longue le dimanche") { it?.availability.orEmpty() },
            Blank("level", "Niveau, records", required = false, hint = "facultatif") { it?.level.orEmpty() },
            Blank("volume", "Volume actuel", required = false, hint = "facultatif, ex. 45 km/sem") { it?.weeklyVolume.orEmpty() },
            Blank("injuries", "Blessures, contraintes", required = false, hint = "facultatif") { it?.injuries.orEmpty() },
            Blank("sports", "Autres sports à conserver", required = false, hint = "facultatif, ex. muscu 2×/sem, vélo le samedi"),
        ),
        details = { s ->
            """
            1. Le modèle principal (${s.llmModel}) vérifie ton profil et pose les questions qui manquent, sans appel au modèle approfondi.
            2. Dès que tout est réuni (souvent dès ce message si les champs sont remplis), il consulte le modèle approfondi (${s.llmPlanModel}). Celui-ci reçoit un brief et tes données, et présente la structure : phases, volume, séances clés, semaines allégées, affûtage.
            3. Après ton accord, seconde consultation : création du plan dans COROS, en propositions à valider d'un tap.
            Chaque consultation compte 3 appels au plus et peut prendre jusqu'à 30 min ; tu peux quitter l'app, une notification te prévient. Ordre de grandeur : 0,1 $ par appel du modèle approfondi.
            Contraintes COROS : 4 à 16 semaines, début sous 14 jours, course, vélo et trail.
            """.trimIndent()
        },
    )

    /** Bandeau d'une discussion : ce que fait le mode en deux mots, une phrase, le détail (ⓘ). */
    data class Info(val summary: String, val tagline: String, val details: (Settings) -> String)

    private val RACE = Info(
        summary = "Briefing de course",
        tagline = "Le modèle principal réunit les données, le modèle approfondi rédige le briefing.",
        details = { s ->
            "Prédictions COROS, séances restantes, météo du départ et hydratation sont réunies par ${s.llmModel}, puis ${s.llmPlanModel} rédige " +
                "l'objectif, le plan d'allure, l'échauffement, la nutrition et la check-list. Jusqu'à 30 min ; notification à la fin."
        },
    )

    private val BLOCK = Info(
        summary = "Bilan de fin de bloc",
        tagline = "Le bloc qui s'achève avec ta course : début face à fin, résultat, puis le cap du bloc suivant.",
        details = { s ->
            "Les chiffres (volume, km, séances clés, muscu, charge, intensité, efficacité des footings, récupération, prédictions COROS) et les " +
                "graphiques du bloc sont calculés sur le téléphone ; ${s.llmModel} les commente. Ni création ni modification de séance ici."
        },
    )

    fun info(mode: AgentMode): Info? = of(mode)?.let { Info(it.summary, it.tagline, it.details) } ?: RACE.takeIf { mode == AgentMode.RACE }

    /** Bandeau d'une discussion : celui du bilan de fin de bloc pour une discussion de ce bilan (mode du bilan mensuel). */
    fun info(mode: AgentMode, title: String): Info? = if (mode == AgentMode.MONTHLY && BlockReview.isBlockTitle(title)) BLOCK else info(mode)

    private val DAYS = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")

    private fun hour(h: Int, m: Int = 0) = if (m == 0) "$h h" else "$h h ${m.toString().padStart(2, '0')}"

    /** Horaires tirés des réglages (et non des valeurs par défaut). */
    fun checkInSchedule(s: Settings): String =
        if (s.checkInEnabled) {
            "Le check-in automatique de ${hour(s.checkInHour, s.checkInMinute)} n'appelle l'IA qu'en cas d'alerte ou de ressenti « Fatigué / douleur » ; ce bouton la lance tout de suite."
        } else {
            "Le check-in automatique est désactivé dans les réglages ; ce bouton lance l'analyse à la demande."
        }

    fun weeklySchedule(s: Settings): String =
        if (s.weeklyEnabled) {
            "Le bilan se fait aussi automatiquement le ${DAYS[(s.weeklyDay - 1).coerceIn(0, 6)]} à ${hour(s.weeklyHour)}."
        } else {
            "Le bilan automatique est désactivé dans les réglages."
        }

    fun monthlySchedule(s: Settings): String =
        if (s.monthlyEnabled) {
            "Le bilan du mois écoulé se fait aussi automatiquement le 1er du mois à ${hour(s.weeklyHour)}."
        } else {
            "Le bilan mensuel automatique est désactivé dans les réglages."
        }

    fun of(mode: AgentMode): Starter? = when (mode) {
        AgentMode.CHECKIN -> CHECKIN
        AgentMode.WEEKLY -> WEEKLY
        AgentMode.MONTHLY -> MONTHLY
        AgentMode.PLAN -> PLAN
        else -> null
    }

    fun prefill(starter: Starter, profile: AthleteProfileEntity?): Map<String, String> =
        starter.blanks.associate { it.key to it.prefill(profile).trim() }

    /** Champs obligatoires encore vides. */
    fun missing(starter: Starter, values: Map<String, String>): List<Blank> =
        starter.blanks.filter { it.required && values[it.key].isNullOrBlank() }

    /** Message envoyé au coach ; un champ obligatoire vide reste visible comme un trou « [libellé] ». */
    fun assemble(starter: Starter, values: Map<String, String>): String {
        val blanks = starter.blanks.associateBy { it.key }
        return starter.lines.mapNotNull { line ->
            val key = FIELD.find(line)?.groupValues?.get(1) ?: return@mapNotNull line
            val value = values[key]?.trim().orEmpty()
            val blank = blanks[key]
            when {
                value.isNotEmpty() -> line.replace("{$key}", value)
                blank?.required == true -> line.replace("{$key}", "[${blank.label}]")
                else -> null
            }
        }.joinToString("\n")
    }

    /** Trous restants dans un message modifié à la main. */
    fun hasHoles(text: String, starter: Starter): Boolean = starter.blanks.any { "[${it.label}]" in text }
}
