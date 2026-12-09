package com.timot.coroscoach.agent

/**
 * Stub par défaut (dépôt Git public) : aucun modèle personnel embarqué.
 * Pour activer le détecteur d'anomalie FC entraîné sur ton historique Strava, génère
 * `app/src/localModel/java/com/timot/coroscoach/agent/LocalHrAnomalyModel.kt` via
 * `colab/kinetiq_personal_ml.ipynb` (voir README).
 */
object LocalHrAnomalyModel : HrAnomalyPredictor {
    override val isAvailable: Boolean = false
    override val modelInfo: String? = null
    override val trainedUntilDate: String? = null
    override val peakFormBpm: Double? = null
    override val elevatedBpm: Double? = null
    override val overreachingBpm: Double? = null
    override fun predictHr(input: HrAnomaly.Input): Double? = null
}
