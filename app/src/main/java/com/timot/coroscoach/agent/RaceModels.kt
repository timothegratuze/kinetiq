package com.timot.coroscoach.agent

import kotlin.math.abs
import kotlin.math.ln

/**
 * Modèles de préparation par distance, choisis par l'app (jamais par l'IA). Principes communs, appliqués par
 * [FramePlanner] : hausse de volume de 10 % au plus sur la moyenne des 3 semaines précédentes, cycle 3:1 (une semaine
 * allégée de 25 % après trois de charge), 80/20 (Seiler : au plus 2 séances clés et une sortie longue), affûtage de
 * 41 à 60 % de volume en gardant l'intensité (Bosquet 2007), sortie longue relevée de 10 % au plus d'une semaine à
 * l'autre (Frandsen 2025). Durées, séances clés et plafonds de sortie longue d'après les pratiques d'entraînement
 * établies (Daniels, Pfitzinger pour le marathon) ; les facteurs de pic sont un choix prudent de l'app.
 * Ultra (65 km et plus, dont les boucles d'un backyard), d'après le guide de préparation d'une backyard de RunMotion :
 * 12 semaines avec une base marathon ou trail (plus pour un premier ultra), l'essentiel en endurance, une séance de
 * qualité par semaine (seuil ou fractionné long), sorties longues enchaînées samedi et dimanche plutôt que des
 * sorties toujours plus longues. Recoupé avec deux plans d'entraîneurs (Vert.run, Multiday Running) : 12 à 16
 * semaines sur une base d'environ 40 km par semaine (8 à 12 de plus sinon), pic de 50 à 70 km par semaine, affûtage
 * de 2 semaines à environ 60 puis 40 % du pic ; ils divergent sur la sortie longue (2 h 30 au plus pour l'un, 4 à 6 h
 * pour l'autre). Sur 100 km, le volume hebdomadaire prédit mieux le temps que l'allure d'entraînement (Tanda et
 * Knechtle 2015, 169 finisseurs à 70 ± 28 km par semaine). Choix : plafond de sortie longue de 4 h (l'athlète),
 * pic à 2 fois le volume de départ (l'app, dans la fourchette des plans pour un départ vers 33 km par semaine).
 */
object RaceModels {
    enum class Distance(val km: Double, val label: String) {
        FIVE_K(5.0, "5 km"),
        TEN_K(10.0, "10 km"),
        HALF(21.0975, "semi"),
        MARATHON(42.195, "marathon"),
        ULTRA(100.0, "ultra"),
        ;

        companion object {
            /** Modèle le plus proche de [km] (écart relatif) ; exact à 4 % près. Ultra dès 65 km. */
            fun nearest(km: Double): Pair<Distance, Boolean> {
                val best = entries.minBy { abs(ln(km / it.km)) }
                return best to (abs(km - best.km) / best.km <= 0.04)
            }
        }
    }

    enum class Phase(val label: String) {
        BASE("Base"),
        SPECIFIC("Spécifique"),
        TAPER("Affûtage"),
        RECOVERY("Récupération"),
    }

    /** Types de séance attendus dans une semaine. */
    enum class Slot(val label: String) {
        THRESHOLD("seuil"),
        VO2("VMA"),
        SPEED("vitesse"),
        RACE_PACE("allure de course"),
        LONG("sortie longue"),
        LONG_PACE("sortie longue avec blocs à allure de course"),

        /** Ultra : deux jours de suite en endurance (le correcteur [PlanRules] les laisse passer). */
        LONG_DOUBLE("sorties longues enchaînées samedi et dimanche"),
        RACE("course"),
        ;

        val long: Boolean get() = this == LONG || this == LONG_PACE || this == LONG_DOUBLE
    }

    data class Model(
        val distance: Distance,
        val minWeeks: Int,
        val maxWeeks: Int,
        val specificWeeks: Int,
        /** Volume de chaque semaine d'affûtage en part du pic ; la dernière est la semaine de course (course non comptée). */
        val taper: List<Double>,
        val taperDays: String,
        val longRunCapMin: Int,
        /** Plafond en distance (marathon : 32 km), en plus des minutes. */
        val longRunCapKm: Double? = null,
        /** Pic de volume visé, en multiple du volume actuel (atteint seulement si la progression le permet). */
        val peakFactor: Double,
        /** Séances de qualité de la phase de base, la principale d'abord : 2 avec 4 jours de course ou plus, la première seule sinon. */
        val baseKeys: List<Slot>,
        val specificKeys: List<Slot>,
        val taperKeys: List<Slot>,
        val specificLong: Slot,
        /** But de la phase spécifique, repris dans le « pourquoi » des semaines. */
        val goal: String,
    )

    /** Phase de base : le seuil, puis de la vitesse (efforts courts, récupération complète), peu coûteuse en fatigue. L'ultra n'a que le seuil. */
    val BASE_KEYS = listOf(Slot.THRESHOLD, Slot.SPEED)

    val FIVE_K = Model(
        distance = Distance.FIVE_K, minWeeks = 8, maxWeeks = 12, specificWeeks = 4,
        taper = listOf(0.6), taperDays = "7 à 10 jours", longRunCapMin = 75, peakFactor = 1.2,
        baseKeys = BASE_KEYS, specificKeys = listOf(Slot.VO2, Slot.SPEED), taperKeys = listOf(Slot.VO2),
        specificLong = Slot.LONG,
        goal = "VO2max (fractions de 2 à 5 min à 95-100 % de VMA) et vitesse",
    )

    val TEN_K = Model(
        distance = Distance.TEN_K, minWeeks = 10, maxWeeks = 14, specificWeeks = 5,
        taper = listOf(0.8, 0.55), taperDays = "10 jours", longRunCapMin = 90, peakFactor = 1.3,
        baseKeys = BASE_KEYS, specificKeys = listOf(Slot.VO2, Slot.THRESHOLD), taperKeys = listOf(Slot.RACE_PACE),
        specificLong = Slot.LONG,
        goal = "VO2max et seuil (fractions au seuil, blocs à allure 10 km)",
    )

    val HALF = Model(
        distance = Distance.HALF, minWeeks = 12, maxWeeks = 16, specificWeeks = 6,
        taper = listOf(0.75, 0.55), taperDays = "10 à 14 jours", longRunCapMin = 120, peakFactor = 1.4,
        baseKeys = BASE_KEYS, specificKeys = listOf(Slot.THRESHOLD, Slot.RACE_PACE), taperKeys = listOf(Slot.RACE_PACE),
        specificLong = Slot.LONG_PACE,
        goal = "seuil et tempo, blocs à allure semi, sorties longues de 90 à 120 min avec segments à allure",
    )

    val MARATHON = Model(
        distance = Distance.MARATHON, minWeeks = 16, maxWeeks = 20, specificWeeks = 8,
        taper = listOf(0.8, 0.65, 0.45), taperDays = "14 à 21 jours", longRunCapMin = 180, longRunCapKm = 32.0, peakFactor = 1.6,
        baseKeys = BASE_KEYS, specificKeys = listOf(Slot.RACE_PACE, Slot.THRESHOLD), taperKeys = listOf(Slot.RACE_PACE),
        specificLong = Slot.LONG_PACE,
        goal = "sorties longues avec blocs à allure marathon (3 h ou 32 km au plus) et seuil",
    )

    val ULTRA = Model(
        distance = Distance.ULTRA, minWeeks = 12, maxWeeks = 24, specificWeeks = 6,
        taper = listOf(0.6, 0.4), taperDays = "14 jours", longRunCapMin = 240, peakFactor = 2.0,
        baseKeys = listOf(Slot.THRESHOLD), specificKeys = listOf(Slot.THRESHOLD), taperKeys = listOf(Slot.THRESHOLD),
        specificLong = Slot.LONG_DOUBLE,
        goal = "courir fatigué en endurance (sorties longues enchaînées samedi et dimanche, 4 h au plus, course et marche active) et une séance au seuil ou de fractionné long",
    )

    fun of(distance: Distance): Model = when (distance) {
        Distance.FIVE_K -> FIVE_K
        Distance.TEN_K -> TEN_K
        Distance.HALF -> HALF
        Distance.MARATHON -> MARATHON
        Distance.ULTRA -> ULTRA
    }
}

/**
 * Jours faciles après une course (règle empirique d'un jour facile par mile couru, Jack Foster, arrondie) : 5 km 5 j,
 * 10 km 7 j, semi 12 j (10 à 14), marathon 24 j (21 à 28). Pas de séance clé pendant ces jours.
 */
object RecoveryRules {
    fun days(km: Double): Int = when {
        km <= 7.5 -> 5
        km <= 15.0 -> 7
        km <= 30.0 -> 12
        else -> 24
    }
}
