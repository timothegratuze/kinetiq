package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteStatusEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

/**
 * Statut déclaré (malade, voyage, reprise) et ce qu'il change, d'après :
 * - consensus IOC 2022 sur les infections respiratoires (pas d'entraînement avec fièvre ou symptômes généraux,
 *   reprise par un essai de 10-20 min à 60-70 % puis paliers) ;
 * - protocole de reprise progressive BJSM 2022 (au moins J5 si symptômes au-dessus du cou, J10 en dessous) ;
 * - décalage horaire : ~1 jour de réadaptation par fuseau vers l'est, ~0,5 vers l'ouest (Janse van Rensburg 2021).
 * Les pourcentages de charge de reprise relèvent de la pratique de terrain : aucune valeur n'est validée.
 */
object AthleteStatus {
    enum class Kind(val key: String, val label: String) {
        /** Symptômes au-dessus du cou seulement (nez, gorge), sans fièvre. */
        SICK_HEAD("sick_head", "Malade (nez, gorge)"),

        /** Fièvre, courbatures, toux, fatigue générale : symptômes sous le cou ou généraux. */
        SICK_BODY("sick_body", "Malade (fièvre ou sous le cou)"),
        TRAVEL("travel", "Voyage"),
        RETURN("return", "Reprise");

        companion object {
            fun of(key: String): Kind? = entries.firstOrNull { it.key == key }
        }
    }

    /** Ce que le statut change : texte pour l'athlète et le coach, alertes mises en sourdine. */
    data class Guidance(
        val kind: Kind,
        val day: Int,
        val title: String,
        val advice: List<String>,
        /** Pas de séance d'intensité tant que ce statut dure. */
        val noIntensity: Boolean,
        /** Signaux de charge (ratios, monotonie) faussés par l'arrêt : en sourdine. */
        val muteLoadSignals: Boolean,
        /** VFC, FC repos et sommeil perturbés pour une raison connue : ne déclenchent pas le coach. */
        val mutePhysioAlerts: Boolean,
        /** Jour à partir duquel une reprise normale est envisageable (null : non défini). */
        val normalFrom: LocalDate?,
    )

    const val RED_FLAGS = "Douleur ou oppression thoracique, palpitations au repos, essoufflement inhabituel ou malaise : " +
        "consulte un médecin avant toute reprise."

    /** Durée par défaut de la reprise, au-delà de laquelle elle se termine d'elle-même. */
    const val RETURN_DAYS = 21L

    fun dayOf(status: AthleteStatusEntity, today: LocalDate): Int =
        (ChronoUnit.DAYS.between(LocalDate.parse(status.startDate), today).toInt() + 1).coerceAtLeast(1)

    /** Jours de réadaptation après un voyage (arrondi au jour supérieur). */
    fun travelDays(timezones: Int, eastward: Boolean): Int = ceil(timezones * if (eastward) 1.0 else 0.5).toInt()

    /** Statut encore actif à [today] : une reprise s'arrête d'elle-même après [RETURN_DAYS] jours. */
    fun active(status: AthleteStatusEntity?, today: LocalDate): AthleteStatusEntity? {
        status ?: return null
        if (status.endDate != null) return null
        if (Kind.of(status.kind) == Kind.RETURN && dayOf(status, today) > RETURN_DAYS) return null
        return status
    }

    fun guidance(status: AthleteStatusEntity, today: LocalDate): Guidance? {
        val kind = Kind.of(status.kind) ?: return null
        val start = LocalDate.parse(status.startDate)
        val day = dayOf(status, today)
        return when (kind) {
            Kind.SICK_HEAD -> Guidance(
                kind, day, "Malade (nez, gorge), J$day",
                listOf(
                    "Pas d'intensité. Endurance facile seulement si tu te sens bien, sinon repos.",
                    "Reprise normale au plus tôt à J5 (${start.plusDays(4).fr()}), après un essai de 10-20 min à 60-70 % de l'intensité habituelle.",
                    "Fièvre, courbatures ou toux qui apparaissent : passe en « fièvre ou sous le cou ».",
                    RED_FLAGS,
                ),
                noIntensity = true, muteLoadSignals = true, mutePhysioAlerts = true, normalFrom = start.plusDays(4),
            )
            Kind.SICK_BODY -> Guidance(
                kind, day, "Malade (fièvre ou sous le cou), J$day",
                listOf(
                    "Repos complet tant qu'il y a fièvre, frissons, courbatures ou fatigue générale.",
                    "Puis au moins 2 jours d'activité légère, avant de remonter par paliers d'au moins 48 h.",
                    "Reprise normale au plus tôt à J10 (${start.plusDays(9).fr()}).",
                    RED_FLAGS,
                ),
                noIntensity = true, muteLoadSignals = true, mutePhysioAlerts = true, normalFrom = start.plusDays(9),
            )
            Kind.TRAVEL -> {
                val zones = status.timezones ?: 0
                val east = status.eastward ?: true
                val adapt = travelDays(zones, east)
                val adapted = start.plusDays(adapt.toLong())
                val inAdaptation = zones > 0 && today.isBefore(adapted)
                Guidance(
                    kind, day,
                    "Voyage, J$day" + if (zones > 0) " (${zones} fuseau(x) vers l'${if (east) "est" else "ouest"})" else "",
                    buildList {
                        if (zones > 0) {
                            add("Réadaptation d'environ $adapt jour(s) : séances clés plutôt à partir du ${adapted.fr()}.")
                            add("Sommeil et VFC perturbés pendant ce temps : ce n'est pas un signal de fatigue.")
                        } else {
                            add("Sans décalage horaire : la fatigue du trajet passe en général en 1 à 2 jours.")
                        }
                        add("Hydrate-toi pendant le trajet ; une sortie facile à la lumière du jour aide à se recaler.")
                    },
                    noIntensity = false, muteLoadSignals = false, mutePhysioAlerts = inAdaptation || day <= 1, normalFrom = adapted,
                )
            }
            Kind.RETURN -> Guidance(
                kind, day, "Reprise, J$day",
                listOf(
                    "Premier jour : essai de 10 à 20 min à 60-70 % de l'intensité habituelle. Pas de fatigue anormale ni de symptôme le lendemain : on continue.",
                    "Remonte par paliers d'au moins 48 h. Repère de terrain (non validé) : ~50 % de ta charge habituelle la première semaine, puis +10 à 20 % par semaine.",
                    "Les ratios de charge sont faussés après une pause (la charge de fond a fondu) : ils sont mis en sourdine pendant ${RETURN_DAYS} jours.",
                    "Symptômes qui reviennent : redescends d'un palier.",
                ),
                noIntensity = day <= 2, muteLoadSignals = true, mutePhysioAlerts = false, normalFrom = start.plusDays(RETURN_DAYS),
            )
        }
    }

    /** Bloc pour le contexte du coach. */
    fun describe(status: AthleteStatusEntity, today: LocalDate): String? {
        val g = guidance(status, today) ?: return null
        return buildString {
            appendLine("${g.title} (depuis le ${LocalDate.parse(status.startDate).fr()})" + status.note.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty())
            g.advice.forEach { appendLine("- $it") }
            if (g.noIntensity) appendLine("- Ne propose aucune séance d'intensité tant que ce statut dure ; adapte le plan à la demande de l'athlète.")
            if (g.muteLoadSignals) appendLine("- Les signaux de charge (ratios, monotonie) sont faussés : ne t'appuie pas dessus.")
        }.trim()
    }

    private fun LocalDate.fr(): String = "$dayOfMonth/${"%02d".format(java.util.Locale.FRENCH, monthValue)}"
}
