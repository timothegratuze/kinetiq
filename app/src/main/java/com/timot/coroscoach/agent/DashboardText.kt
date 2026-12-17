package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.DailyMetricEntity
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Textes de l'écran Suivi : verdict en une phrase sous chaque titre (d'après les données), explication derrière ⓘ
 * (à quoi ça sert, comment lire, quoi viser), et bilan de forme en tête d'écran.
 */
object DashboardText {

    const val RATIO_LOW = LoadThresholds.RATIO_LOW
    const val RATIO_HIGH = LoadThresholds.RATIO_HIGH

    val INFO_TRAJECTORY = """
        À quoi ça sert : savoir si tu es en route vers ton objectif de course.
        Comment lire : la courbe est la prédiction COROS du jour pour la distance de la course (elle suit ta VO2max et tes allures récentes) ; la ligne horizontale est ton objectif. La courbe doit descendre vers la ligne.
        Quoi viser : passer sous l'objectif avant la course. « En retard » indique le gain à trouver par semaine : s'il est nettement plus rapide que tes progrès des dernières semaines, l'objectif est sans doute trop ambitieux. La prédiction est une estimation (celles des montres sont peu validées, surtout au marathon) : lis-la comme une fourchette.
    """.trimIndent()

    val INFO_STRIDE_CADENCE = """
        À quoi ça sert : suivre ton nombre de pas par minute sur tes footings.
        Comment lire : la cadence monte avec l'allure, compare des footings à allure proche. Elle varie d'un coureur à l'autre (taille, longueur de jambe) : 180 pas/min n'est pas une norme.
        Quoi viser : pas de valeur idéale. L'augmenter de 5 à 10 % réduit la charge sur le genou et la hanche : une option en cas de douleur au genou, à voir avec le coach, pas un gain de performance démontré.
    """.trimIndent()

    val INFO_STRIDE_GROUND = """
        À quoi ça sert : suivre le temps de contact du pied avec le sol à chaque pas.
        Comment lire : il raccourcit quand l'allure augmente. Mesuré au poignet, il vaut surtout en tendance.
        Quoi viser : pas de valeur à atteindre. La force lourde et la pliométrie, la piste la mieux étayée pour l'économie de course, peuvent le raccourcir ; une hausse en fin de sortie signe souvent la fatigue.
    """.trimIndent()

    val INFO_STRIDE_OSCILLATION = """
        À quoi ça sert : suivre le rebond vertical à chaque foulée.
        Comment lire : en centimètres, sur tes footings ; à lire avec le ratio vertical, qui le rapporte à la longueur de foulée.
        Quoi viser : pas de valeur cible fiable. Un rebond moindre est associé à une meilleure économie dans plusieurs études, sans que le corriger volontairement ait montré un bénéfice.
    """.trimIndent()

    val INFO_STRIDE_RATIO = """
        À quoi ça sert : rapporter l'oscillation verticale à la longueur de foulée (en %).
        Comment lire : plus bas, moins de rebond par mètre parcouru ; il baisse souvent quand l'allure augmente.
        Quoi viser : à suivre en tendance, aucun seuil validé.
    """.trimIndent()

    val INFO_STRIDE_LENGTH = """
        À quoi ça sert : suivre la distance parcourue à chaque pas.
        Comment lire : elle s'allonge avec l'allure (la vitesse, c'est la cadence multipliée par la longueur de foulée).
        Quoi viser : pas de cible. La vitesse vient de l'entraînement, pas d'une foulée allongée de force.
    """.trimIndent()

    val INFO_STRIDE_TREND = """
        À quoi ça sert : voir l'évolution d'une mesure sur tes footings stables (ni fractionné, ni séance clé, ni sortie longue), le 1er km exclu.
        Comment lire : un point par footing. L'allure est dans la vue tableau : une variation d'allure suffit à déplacer la courbe.
        Quoi viser : une courbe stable. Une variation nette sans changement d'allure mérite d'en parler au coach.
    """.trimIndent()

    val INFO_STRIDE_DRIFT = """
        À quoi ça sert : voir si ta foulée tient jusqu'au bout des sorties d'au moins 7 km.
        Comment lire : écart entre le dernier et le premier tiers de la sortie, 1er km exclu. Un temps au sol qui monte et une cadence qui baisse traduisent souvent une fatigue musculaire ; la chaleur, le dénivelé ou une fin plus lente jouent aussi.
        Quoi viser : une dérive faible et stable. Si elle se creuse, la force, la pliométrie et des sorties longues progressives y répondent : parles-en au coach.
    """.trimIndent()

    fun formInfo(metric: RunningForm.Metric): String = when (metric) {
        RunningForm.Metric.CADENCE -> INFO_STRIDE_CADENCE
        RunningForm.Metric.GROUND -> INFO_STRIDE_GROUND
        RunningForm.Metric.OSCILLATION -> INFO_STRIDE_OSCILLATION
        RunningForm.Metric.RATIO -> INFO_STRIDE_RATIO
        RunningForm.Metric.STRIDE -> INFO_STRIDE_LENGTH
    }

    val INFO_PREDICTIONS = """
        À quoi ça sert : vérifier sur tes courses si la prédiction COROS et tes objectifs tiennent, et en tenir compte pour les suivants.
        Comment lire : l'écart compare ton temps à la dernière prédiction COROS d'avant-course, en général celle de la veille (+ = plus lent que prévu), et à ton objectif. Seules comptent les courses A et B sur route, courues pour le temps. Une course à plus de 10 % de la prédiction (chaleur, parcours, blessure) reste affichée mais sort de la moyenne. L'exposant de Riegel vient de deux courses à des distances différentes, à moins de 4 mois d'écart.
        Quoi viser : un écart moyen proche de 0. À partir de 2 courses, l'objectif suggéré intègre l'écart moyen (plafonné à ±5 %) ; avec 2 ou 3 courses, c'est encore un repère fragile.
    """.trimIndent()

    val INFO_PROGRESS = """
        À quoi ça sert : voir tes chronos évoluer dans le temps, distance par distance, et comparer les distances entre elles.
        Comment lire : un point par course, à sa date réelle (l'écart entre deux points suit le temps écoulé), dans la couleur de sa priorité (A orange, B bleu) ; plus haut = plus rapide. Les courses C et les accompagnements, pas courus pour le temps, n'y figurent pas. « Équivalent 10 km » ramène chaque course sur route au 10 km par la formule de Riegel : un semi et un 5 km se comparent sur la même courbe. En trail, l'allure au km-effort (temps ÷ (km + D+/100)) rapproche des trails de longueur et de dénivelé différents, en ordre de grandeur. Le temps retenu est l'officiel s'il est saisi, sinon celui de la montre.
        Quoi viser : une tendance qui descend sur tes courses A ; une course B plus lente n'est pas un recul si elle n'était pas courue à fond.
    """.trimIndent()

    val INFO_HISTORY = """
        À quoi ça sert : comparer des courses de distances différentes, et savoir ce qu'un résultat vaut ailleurs.
        Comment lire : le temps retenu est l'officiel s'il est saisi, sinon celui de la montre. L'équivalence sur route suit la formule de Riegel (temps × rapport des distances puissance 1,06, ou ton exposant personnel dès que deux courses proches le donnent), de 3 à 43 km. Elle est fiable jusqu'au semi, souvent optimiste au marathon si le volume et les sorties longues ne suivent pas. En trail, avec le D+ saisi, la même formule s'applique au km-effort de l'ITRA (km + D+/100) : un ordre de grandeur, ni le terrain, ni la technicité, ni la descente ne comptent, et l'ultra ralentit plus que la formule ne le dit ; les records de trail comparent l'allure au km-effort par catégorie ITRA. En triathlon, l'équivalence entre formats vient de rapports moyens de temps d'amateurs : un ordre de grandeur, le parcours vélo et la natation comptent plus que la distance. La meilleure performance est la course au meilleur équivalent 10 km.
        Quoi viser : des équivalences qui montent d'une saison à l'autre ; un écart net entre une course et ses équivalents dit où tu es plus à l'aise (vitesse ou endurance).
    """.trimIndent()

    val INFO_LOAD = """
        À quoi ça sert : suivre la fatigue récente face à ta condition.
        Comment lire : le court terme est la charge récente (environ la dernière semaine) : c'est ta fatigue. Le long terme est ta charge de fond sur plusieurs semaines : c'est ta condition. On progresse quand le long terme monte doucement, semaine après semaine.
        Quoi viser : un court terme un peu au-dessus du long terme pendant les semaines de travail, en dessous pendant les semaines allégées et avant une course.
    """.trimIndent()

    val INFO_RATIO = """
        À quoi ça sert : repérer une hausse de charge trop brutale.
        Comment lire : ratio = charge court terme ÷ charge long terme (COROS). 1 = tu t'entraînes comme d'habitude.
        Quoi viser : de 0,8 à 1,5, zone « Optimized » de COROS (zone teintée). Sous 0,8 : récupération ou perte de condition (normal en affûtage ou en vacances). Au-dessus de 1,5 : hausse brutale, vérifie ta fatigue et allège si elle s'ajoute. Ce ratio ne prédit pas les blessures de façon fiable ; une sortie bien plus longue que d'habitude compte davantage (pic de séance).
    """.trimIndent()

    val INFO_FOSTER = """
        À quoi ça sert : une deuxième mesure de charge, qui tient compte de ton ressenti et de tous les sports (méthode de Foster).
        Comment lire : charge de séance = durée en minutes × RPE (1 à 10). Le RPE vient de tes débriefs ; sans débrief (salle, padel…), il est estimé : séance clé 7, course ou vélo 4, autre 5. La monotonie compare la moyenne des 7 derniers jours à leurs écarts : des journées toutes pareilles, sans jour facile, la font monter. La contrainte = charge × monotonie.
        Quoi viser (repères de terrain) : au plus 30 % au-dessus de ta moyenne des 4 semaines (alerte à 50 %) ; monotonie sous 1,5 (alerte à 2) ; une contrainte qui ne s'envole pas par rapport aux semaines précédentes. Semaines du lundi au dimanche, la dernière est en cours.
    """.trimIndent()

    val INFO_SESSION_LOAD = """
        À quoi ça sert : voir d'où vient ta charge chaque semaine, sport par sport, avec la charge que la montre mesure pour chaque séance (salle et padel compris).
        Comment lire : chaque barre empile les sports de la semaine. Elle complète Foster (durée × RPE), qui doit estimer le RPE des séances non débriefées.
        Quoi viser : une progression graduelle, sans à-coups, et une semaine plus légère régulièrement (souvent toutes les 3 ou 4). La règle des 10 % par semaine n'est pas démontrée. Un signal apparaît quand les 7 derniers jours dépassent 130 % de ta moyenne sur 4 semaines.
    """.trimIndent()

    val INFO_INTENSITY = """
        À quoi ça sert : vérifier que tes footings sont vraiment faciles, et doser la part d'intensité de tes courses.
        Comment lire : chaque tour est classé selon son allure (corrigée du dénivelé), comparée à ton allure au seuil COROS du moment. Facile : au moins 14 % plus lent que le seuil (endurance, récupération). Modéré : tempo et seuil. Dur : plus vite que le seuil (VMA). Un tour au km qui mêle effort et récupération compte selon son allure moyenne. Vélo, natation et muscu ne sont pas comptés.
        Quoi viser : environ 75 à 80 % du temps en facile, le repère des coureurs d'endurance entraînés (Seiler). Plus de facile est normal en reprise ; nettement moins signale souvent des footings trop rapides.
    """.trimIndent()

    val INFO_LIMITER = """
        À quoi ça sert : repérer la qualité qui freine le plus pour ta course visée (la prochaine course A, sinon B), pour orienter les prochaines séances.
        Comment lire : sur les 8 dernières semaines, trois qualités sont mesurées d'après les tours de tes sorties, chacune face à un repère. Tenue des répétitions : régularité de l'allure de tes fractionnés à répétitions égales (moins de 3 % de variation), seulement si elle baisse en fin de série. Endurance aérobie : découplage entre FC et allure sur tes sorties continues d'au moins 45 min (moins de 5 %). Répartition : part du temps en facile (75 à 80 %). Elles sont rangées selon la distance : le travail rapide d'abord sur 5 et 10 km, l'endurance d'abord sur semi et marathon. Le point à travailler est la première sous son repère.
        Quoi viser : toutes au repère. C'est une piste, pas un diagnostic : les repères sont des repères de terrain, et l'économie de course n'est pas mesurée. Parles-en au coach avant de changer ton plan.
    """.trimIndent()

    val INFO_SWOLF = """
        À quoi ça sert : suivre l'efficacité de ta nage, surtout ton crawl. Le SWOLF d'une longueur est son temps en secondes plus le nombre de mouvements de bras comptés par la montre (un mouvement = un cycle du bras qui la porte).
        Comment lire : plus il est bas, mieux c'est : tu vas plus vite, tu glisses plus, ou les deux. COROS ne dit pas quelle nage a servi pour chaque longueur : la valeur retenue est la médiane de la meilleure moitié de tes longueurs, ce qui revient à ton crawl tant qu'il domine la séance (la brasse est plus lente). Seul le bassin où tu nages le plus souvent compte : le SWOLF dépend de la longueur du bassin et de ta taille, compare-toi seulement à toi-même.
        Quoi viser : une baisse lente sur plusieurs semaines. Une séance enchaînée (60 m, 100 m sans pause) le fait monter un peu : la fatigue allonge tes longueurs.
        D'où ça vient : repère de terrain utilisé par les montres de natation, pas un indice validé par des études.
    """.trimIndent()

    val INFO_CONTINUOUS = """
        À quoi ça sert : suivre ton endurance dans l'eau, ce qui te limite le plus en reprise.
        Comment lire : la plus longue distance nagée sans t'arrêter au mur pendant la séance, d'après les pauses repérées par la montre. Une longueur ratée par la montre la raccourcit.
        Quoi viser : la série principale de l'étape en cours (60 m, puis 100 m, puis 200 m). Cap passe à l'étape suivante quand tu l'as tenue sur une semaine de deux séances.
        D'où ça vient : progression de l'app, sans IA.
    """.trimIndent()

    fun swolfVerdict(values: List<Double>): String {
        if (values.size < 2) return values.firstOrNull()?.let { "SWOLF ${it.fr(0)} : premier repère." } ?: "Pas encore de longueur lue."
        val recent = values.takeLast(2).average()
        val before = values.dropLast(2).takeLast(4).takeIf { it.isNotEmpty() }?.average() ?: return "SWOLF ${values.last().fr(0)} sur ta dernière séance."
        return when {
            recent <= before - 1 -> "En progrès : SWOLF ${recent.fr(0)} contre ${before.fr(0)} avant."
            recent >= before + 1 -> "En hausse : ${recent.fr(0)} contre ${before.fr(0)} avant (séries plus longues, fatigue ?)."
            else -> "Stable autour de ${recent.fr(0)}."
        }
    }

    fun continuousVerdict(values: List<Double>, target: Int?): String {
        val last = values.lastOrNull() ?: return "Pas encore de séance lue."
        val best = values.max()
        return buildString {
            append("Dernière séance : ${last.fr(0)} m sans pause")
            if (best > last) append(", record ${best.fr(0)} m")
            append(".")
            target?.let { append(if (last >= it) " Série de l'étape ($it m) tenue." else " Objectif de l'étape : $it m.") }
        }
    }

    val INFO_YEAR = """
        À quoi ça sert : voir tes cycles de forme sur un an, au-delà des dernières semaines.
        Comment lire : un point par semaine, la dernière valeur donnée par COROS. VO2max et allure seuil sont estimées par la montre à partir de tes courses ; sur l'allure seuil, plus la courbe descend, plus tu es rapide. La condition est ta charge moyenne sur 6 semaines. Un trou dans la courbe : COROS n'a rien donné cette semaine-là.
        Quoi viser : compare des périodes entières, pas deux semaines voisines. Une baisse de la condition après une course ou une coupure est normale.
    """.trimIndent()

    val INFO_EFFICIENCY = """
        À quoi ça sert : suivre ta forme aérobie sans test, avec la vitesse que tu tiens pour chaque battement de cœur sur tes footings stables.
        Comment lire : la vitesse est corrigée du dénivelé et l'échauffement (2 premiers km) est exclu. Plus la valeur monte, plus tu cours vite pour la même FC. Fractionnés, séances clés et sorties longues (titre SL ou 1 h 30 et plus) n'y figurent pas : la dérive cardiaque d'une longue sortie fausserait la comparaison.
        Quoi viser : une tendance qui monte sur plusieurs semaines. Chaleur, fatigue et manque de sommeil la font baisser ; ne compare que des footings.
        D'où ça vient : cet indice suit les progrès de vitesse et de VO2max (Vesterinen 2014) et a servi à individualiser l'entraînement (Nuuttila 2022).
    """.trimIndent()

    val INFO_HRV = """
        À quoi ça sert : la variabilité de la fréquence cardiaque pendant la nuit reflète ta récupération et ton stress.
        Comment lire : la zone teintée est ta plage normale calculée par COROS. Une nuit isolée sous la plage n'est pas grave ; c'est la tendance sur 7 nuits qui compte.
        Quoi viser : rester dans ta plage. Plusieurs nuits en dessous, ou une moyenne de 7 nuits en baisse nette : allège, dors plus, surveille un début de maladie.
    """.trimIndent()

    val INFO_SLEEP = """
        À quoi ça sert : le sommeil est le premier levier de récupération.
        Comment lire : durée du sommeil principal de chaque nuit, datée du matin du réveil ; la ligne marque 7 h.
        Quoi viser : assez pour te sentir reposé, souvent 7 à 9 h selon ton besoin, et un score COROS de 70 ou plus. Le check-in signale une nuit sous 6 h 30 ou un score sous 60.
    """.trimIndent()

    val INFO_RESTING_HR = """
        À quoi ça sert : la fréquence cardiaque au repos monte avec la fatigue, la chaleur, l'alcool ou un début de maladie.
        Comment lire : une valeur par jour, mesurée par la montre.
        Quoi viser : une courbe stable, qui baisse doucement avec la forme. Plus de 5 bpm au-dessus de ta moyenne : signal à prendre au sérieux (le check-in le relève).
    """.trimIndent()

    val INFO_VOLUME = """
        À quoi ça sert : voir où passe ton temps d'entraînement, tous sports confondus.
        Comment lire : heures par semaine, du lundi au dimanche, empilées par sport ; la dernière semaine est en cours.
        Quoi viser : une hausse graduelle et des semaines allégées régulières (souvent −30 % toutes les 3 ou 4 semaines, une pratique courante). Une sortie bien plus longue que d'habitude est plus risquée qu'une hausse d'une semaine à l'autre.
    """.trimIndent()

    val INFO_SPORT = """
        À quoi ça sert : suivre le volume d'un sport en particulier.
        Comment lire : km ou heures par semaine (tonnage pour la muscu), avec la semaine en cours et la moyenne des 4 précédentes.
        Quoi viser : une progression régulière, sans à-coups ; les sorties longues comptent plus que le total pour une course longue.
    """.trimIndent()

    val INFO_MUSCLE = """
        À quoi ça sert : vérifier que chaque groupe musculaire est assez travaillé, sans déséquilibre.
        Comment lire : séries (ou tonnage) par muscle principal, d'après le nom des exercices : nommés par COROS (séance programmée) ou déclarés au coach (séance libre). En séries par semaine : ✓ dans la cible, ↓ en dessous, ↑ au-dessus.
        Quoi viser : 10 à 20 séries par muscle et par semaine pour progresser (✓) ; autant de tirage que de poussée ; pour un coureur ou un cycliste, le bas du corps et le gainage en priorité.
    """.trimIndent()

    val INFO_STRENGTH_PROGRESS = """
        À quoi ça sert : suivre ta force exercice par exercice.
        Comment lire : 1RM estimé (charge maximale théorique sur une répétition, formule d'Epley) de ta meilleure série, sur les séries de 15 répétitions au plus.
        Quoi viser : une hausse lente et régulière ; une baisse durable peut signaler de la fatigue ou un manque de régularité.
    """.trimIndent()

    val INFO_FORM_TREND = """
        À quoi ça sert : voir l'effet du cycle sur ta récupération.
        Comment lire : moyennes de la VFC et de la FC de repos, semaine par semaine.
        Quoi viser : une VFC stable ou en hausse et une FC de repos stable ou en baisse.
    """.trimIndent()

    /** Rubriques d'une explication ⓘ (« À quoi ça sert : … ») : intitulé et texte ; une ligne sans intitulé reste entière. */
    fun infoSections(info: String): List<Pair<String?, String>> = info.lines().filter { it.isNotBlank() }.map { line ->
        val i = line.indexOf(" : ")
        // Texte affiché sous son intitulé : il commence par une majuscule, comme une phrase.
        if (i in 1..24) line.substring(0, i).trim() to line.substring(i + 3).trim().replaceFirstChar { it.uppercase() } else null to line.trim()
    }

    fun ratioVerdict(r: Double?): String = when (r?.let(LoadThresholds::zone)) {
        null -> "Pas encore de ratio COROS."
        LoadThresholds.Zone.LOW -> "Ratio ${r.fr(2)} : charge récente faible."
        LoadThresholds.Zone.OPTIMAL -> "Ratio ${r.fr(2)} : dans la zone COROS."
        LoadThresholds.Zone.HIGH -> "Ratio ${r.fr(2)} : hausse brutale, surveille ta fatigue."
    }

    fun loadVerdict(unsorted: List<DailyMetricEntity>): String {
        val metrics = unsorted.sortedBy { it.date }
        val latest = metrics.lastOrNull { it.shortLoad != null && it.longLoad != null } ?: return "Pas encore de charge COROS."
        val short = latest.shortLoad!!
        val long = latest.longLoad!!
        val state = when {
            short > long * 1.1 -> "Tu charges plus que d'habitude."
            short < long * 0.9 -> "Période plus légère que d'habitude."
            else -> "Charge habituelle."
        }
        val before = runCatching { LocalDate.parse(latest.date).minusDays(28).toString() }.getOrNull()
        val past = before?.let { b -> metrics.lastOrNull { it.date <= b && it.longLoad != null }?.longLoad }
        val trend = past?.takeIf { it > 0 }?.let { p ->
            val pct = ((long - p) * 100.0 / p).roundToInt()
            when {
                pct >= 3 -> "\nCondition en hausse (+$pct % en 4 sem.)."
                pct <= -3 -> "\nCondition en baisse (−${-pct} % en 4 sem.)."
                else -> "\nCondition stable sur 4 semaines."
            }
        }.orEmpty()
        return "Court terme $short · long terme $long\n$state$trend"
    }

    private fun DailyMetricEntity.dateOrNull() = runCatching { LocalDate.parse(date) }.getOrNull()

    private fun lastDays(metrics: List<DailyMetricEntity>, today: LocalDate, days: Long) =
        metrics.filter { m -> m.dateOrNull()?.let { !it.isAfter(today) && it.isAfter(today.minusDays(days)) } == true }.sortedBy { it.date }

    fun hrvVerdict(metrics: List<DailyMetricEntity>, today: LocalDate): String {
        val week = lastDays(metrics, today, 7).mapNotNull { it.hrv }
        if (week.isEmpty()) return "Pas de VFC sur les 7 dernières nuits."
        val avg = week.average().roundToInt()
        val range = lastDays(metrics, today, 28).lastOrNull { it.hrvLow != null && it.hrvHigh != null }
        val month = lastDays(metrics, today, 28).mapNotNull { it.hrv }.takeIf { it.size >= 14 }?.average()?.roundToInt()
        val position = when {
            range == null -> ""
            avg < range.hrvLow!! -> ", sous ta plage (${range.hrvLow}–${range.hrvHigh})"
            avg > range.hrvHigh!! -> ", au-dessus de ta plage (${range.hrvLow}–${range.hrvHigh})"
            else -> ", dans ta plage (${range.hrvLow}–${range.hrvHigh})"
        }
        val trend = month?.let { m ->
            when {
                avg < m * 0.95 -> "\nEn baisse face aux 28 nuits ($m ms)."
                avg > m * 1.05 -> "\nEn hausse face aux 28 nuits ($m ms)."
                else -> "\nStable face aux 28 nuits ($m ms)."
            }
        }.orEmpty()
        return "7 nuits : $avg ms$position$trend"
    }

    fun sleepVerdict(metrics: List<DailyMetricEntity>, today: LocalDate): String {
        val week = lastDays(metrics, today, 7)
        val minutes = week.mapNotNull { it.sleepMinutes }
        if (minutes.isEmpty()) return "Pas de sommeil enregistré sur les 7 dernières nuits."
        val short = minutes.count { it < 390 }
        val score = week.mapNotNull { it.sleepScore }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        return "Moyenne ${DashboardStats.hm(minutes.average())}" + (score?.let { " · score $it" } ?: "") +
            when (short) {
                0 -> "\nAucune nuit sous 6 h 30."
                1 -> "\n1 nuit sous 6 h 30."
                else -> "\n$short nuits sous 6 h 30."
            }
    }

    fun restingHrVerdict(metrics: List<DailyMetricEntity>, today: LocalDate): String {
        val values = lastDays(metrics, today, 8).filter { it.restingHr != null }
        val last = values.lastOrNull()?.restingHr ?: return "Pas de FC de repos sur la dernière semaine."
        val before = values.dropLast(1).mapNotNull { it.restingHr }.takeIf { it.isNotEmpty() }?.average() ?: return "Dernière valeur : $last bpm."
        val diff = last - before
        val state = when {
            diff > 5 -> "+${diff.roundToInt()} bpm : à surveiller (fatigue, chaleur, maladie ?)."
            abs(diff) <= 2 -> "Stable."
            diff > 0 -> "Légèrement au-dessus."
            else -> "En dessous : bon signe."
        }
        return "$last bpm · moyenne ${before.roundToInt()}\n$state"
    }

    /** Dernière semaine complète face à la précédente (la semaine en cours est incomplète). */
    fun volumeVerdict(weekly: List<Pair<LocalDate, Double>>): String {
        if (weekly.size < 3) return "Historique trop court pour comparer les semaines."
        val last = weekly[weekly.size - 2].second
        val previous = weekly[weekly.size - 3].second
        val head = "Semaine dernière : ${DashboardStats.hm(last * 60)}"
        if (previous <= 0) return head
        val pct = ((last - previous) * 100 / previous).roundToInt()
        val sign = if (pct >= 0) "+$pct" else "−${-pct}"
        val advice = when {
            pct >= 30 -> " : hausse marquée, surveille fatigue et douleurs."
            pct <= -25 -> " : semaine allégée."
            else -> "."
        }
        return "$head\n$sign % vs la précédente$advice"
    }
}
