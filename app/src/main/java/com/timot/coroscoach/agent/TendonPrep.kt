package com.timot.coroscoach.agent

/**
 * Pré-activation avant une course (isométrie du mollet ou du soléaire, par exemple) : volontairement vide.
 *
 * Aucune source trouvée chez des coureurs sains : Rio 2015 (isométrie et douleur tendineuse) porte sur des patients
 * atteints de tendinopathie rotulienne ; Fletcher 2010 ne montre aucun effet d'un échauffement de ce type sur
 * l'économie de course. Tant que l'athlète n'a ni fourni de source ni validé un choix, [text] renvoie null et rien
 * n'est affiché.
 *
 * Emplacements prévus quand un contenu sera validé : la description d'une séance écrite par l'app
 * (`courseDescription`, seul champ libre accepté par COROS, voir [LegSwitch.easyRun]) et un bloc « Avant la séance »
 * de la carte de la séance du jour.
 */
object TendonPrep {
    /** Consigne de pré-activation, ou null : aucune n'est validée. */
    fun text(): String? = null
}
