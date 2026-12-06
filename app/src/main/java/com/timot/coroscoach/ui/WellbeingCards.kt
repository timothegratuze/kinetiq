package com.timot.coroscoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AthleteStatus
import com.timot.coroscoach.agent.HabitInsights
import com.timot.coroscoach.agent.MuscleFreshness
import com.timot.coroscoach.agent.Wellbeing
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.charts.ChartColors
import com.timot.coroscoach.ui.charts.InfoPanel
import com.timot.coroscoach.ui.charts.InfoToggle
import kotlinx.coroutines.launch
import java.time.LocalDate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import com.timot.coroscoach.ui.theme.KColors
import com.timot.coroscoach.ui.theme.KShapes
import com.timot.coroscoach.ui.theme.Space

/**
 * Statut déclaré (malade, voyage, reprise). Actif : ses consignes (accueil et journal). Sinon, dans le journal
 * seulement ([inJournal]), les choix en un tap ; l'accueil reste épuré.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusCard(container: AppContainer, inJournal: Boolean = false) {
    val today = rememberToday()
    val snack = LocalSnack.current
    val current by remember { container.db.status().observeCurrent() }.collectAsStateWithLifecycle(null)
    val active = AthleteStatus.active(current, today)
    var choosing by remember { mutableStateOf(false) }

    // Un statut change les consignes du coach dès le tap : confirmation à l'écran et « Annuler », qui retire le
    // statut démarré et rouvre le précédent. Portée de l'app : l'écriture aboutit même si la carte change aussitôt.
    fun start(status: AthleteStatusEntity) = container.appScope.launch {
        val previous = container.db.status().current()
        container.db.status().endCurrent(today.toString())
        val id = container.db.status().insert(status)
        val label = AthleteStatus.Kind.entries.firstOrNull { it.key == status.kind }?.label ?: status.kind
        snack?.show("Statut démarré : $label", "Annuler") {
            // Seulement s'il est encore le statut en cours : un statut changé entre-temps n'est pas défait.
            if (container.db.status().current()?.id == id) {
                container.db.status().delete(id)
                previous?.let { container.db.status().update(it) }
            }
        }
    }

    if (choosing) {
        StatusDialog(today, onDismiss = { choosing = false }) { start(it); choosing = false }
    }
    val guidance = active?.let { AthleteStatus.guidance(it, today) }
    if (active == null || guidance == null) {
        if (!inJournal) return
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            SectionTitle("Statut — facultatif")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                AthleteStatus.Kind.entries.forEach { k ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            // Voyage : nombre de fuseaux et sens à préciser ; les autres statuts démarrent tout de suite.
                            if (k == AthleteStatus.Kind.TRAVEL) choosing = true
                            else start(AthleteStatusEntity(kind = k.key, startDate = today.toString()))
                        },
                        label = { Text(k.label) },
                    )
                }
            }
            Text(
                "Malade : pas d'intensité et check-in sans appel au coach. Voyage : VFC et sommeil perturbés sans que ce soit de la fatigue. Reprise : ratios de charge en sourdine.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    // Statut en cours : carte du thème (pas d'aplat), ses consignes puis les actions, renvoyées à la ligne si besoin.
    SectionCard(spacing = Space.s) {
        Text(guidance.title, style = MaterialTheme.typography.titleMedium)
        guidance.advice.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            val sick = guidance.kind == AthleteStatus.Kind.SICK_HEAD || guidance.kind == AthleteStatus.Kind.SICK_BODY
            if (sick) {
                // Guéri : on enchaîne sur la reprise progressive (essai court, puis paliers de 48 h).
                OutlinedButton(onClick = {
                    start(AthleteStatusEntity(kind = AthleteStatus.Kind.RETURN.key, startDate = today.toString(), note = "après : ${guidance.kind.label.lowercase()} depuis le ${active.startDate}"))
                }) { Text("Je vais mieux") }
            }
            TextButton(onClick = {
                container.appScope.launch {
                    val ended = container.db.status().current()
                    container.db.status().endCurrent(today.toString())
                    // Rouvert seulement si aucun autre statut n'a démarré entre-temps (jamais deux statuts en cours).
                    snack?.show("Statut terminé", "Annuler") {
                        if (container.db.status().current() == null) ended?.let { container.db.status().update(it) }
                    }
                }
            }) { Text("Terminer") }
            TextButton(onClick = { choosing = true }) { Text("Changer") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusDialog(today: LocalDate, onDismiss: () -> Unit, onSave: (AthleteStatusEntity) -> Unit) {
    var kind by remember { mutableStateOf<AthleteStatus.Kind?>(null) }
    var zones by remember { mutableIntStateOf(0) }
    var east by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ton statut") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                AthleteStatus.Kind.entries.forEach { k ->
                    FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) })
                }
                if (kind == AthleteStatus.Kind.TRAVEL) {
                    Text("Décalage horaire", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        listOf(0, 1, 2, 3, 6, 9).forEach { z -> FilterChip(selected = zones == z, onClick = { zones = z }, label = { Text(if (z == 0) "aucun" else "$z h") }) }
                    }
                    if (zones > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            FilterChip(selected = east, onClick = { east = true }, label = { Text("vers l'est") })
                            FilterChip(selected = !east, onClick = { east = false }, label = { Text("vers l'ouest") })
                        }
                    }
                }
                Text(
                    "Malade : pas d'intensité, check-in sans appel au coach, alertes de VFC et de charge en sourdine. " +
                        "Voyage : VFC et sommeil perturbés sans que ce soit de la fatigue. Reprise : ratios de charge en sourdine ${AthleteStatus.RETURN_DAYS} jours.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = kind != null, onClick = {
                val k = kind ?: return@TextButton
                onSave(
                    AthleteStatusEntity(
                        kind = k.key,
                        startDate = today.toString(),
                        timezones = zones.takeIf { k == AthleteStatus.Kind.TRAVEL },
                        eastward = east.takeIf { k == AthleteStatus.Kind.TRAVEL && zones > 0 },
                    ),
                )
            }) { Text("Valider") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/** Carte de Suivi au style des graphiques : titre avec ⓘ, verdict, contenu. */
@Composable
private fun InfoCard(title: String, subtitle: String?, info: String, colors: ChartColors, content: @Composable () -> Unit) {
    var showInfo by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().background(colors.surface, KShapes.card).padding(Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            InfoToggle(showInfo, colors) { showInfo = !showInfo }
        }
        if (showInfo) InfoPanel(info, colors)
        subtitle?.let { Text(it, color = colors.textSecondary, fontSize = 12.sp) }
        content()
    }
}

/** Suivi → Récup : fraîcheur musculaire estimée par zone. */
@Composable
fun FreshnessCard(container: AppContainer, colors: ChartColors, openStrength: () -> Unit = {}) {
    val today = rememberToday()
    val states by produceState<List<MuscleFreshness.ZoneState>?>(null, today) {
        // Lecture en échec : liste vide, la carte reste (avec la saisie) et le dit.
        value = runCatchingCancellable { Wellbeing.load(container.db, today, withHabits = false).freshness }.getOrDefault(emptyList())
    }
    val list = states ?: return
    val legs = MuscleFreshness.legsFreeFrom(list)
    InfoCard(
        title = "Fraîcheur musculaire",
        subtitle = when {
            list.isEmpty() -> "Fraîcheur non calculée pour l'instant."
            legs == null -> "Jambes fraîches : séance de qualité possible."
            else -> "Jambes chargées : séance de qualité plutôt à partir du ${legs.dayOfMonth}/${legs.monthValue}."
        },
        info = INFO_FRESHNESS,
        colors = colors,
    ) {
        list.forEach { s ->
            // Point de domaine : Force pour une zone chargée par la muscu, Récupération pour une zone fraîche ; le texte
            // dit la même chose (jamais la couleur seule).
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Box(Modifier.size(8.dp).background(if (s.freeFrom == null) KColors.Recovery else KColors.Force, CircleShape))
                Text(
                    "${s.zone.label} : " + if (s.freeFrom == null) "frais" else "chargé jusqu'au ${s.freeFrom.minusDays(1).dayOfMonth}/${s.freeFrom.minusDays(1).monthValue} inclus — ${s.reason}",
                    color = if (s.freeFrom == null) colors.textSecondary else colors.textPrimary,
                    fontSize = 13.sp,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = openStrength, modifier = Modifier.heightIn(min = Space.touch)) { Text("Saisir ma séance de muscu") }
        }
    }
}

/** Suivi → Récup : constats habitudes → nuits, ou avancement de la collecte. */
@Composable
fun HabitsCard(container: AppContainer, colors: ChartColors) {
    val today = rememberToday()
    val result by produceState<HabitInsights.Result?>(null, today) {
        value = runCatchingCancellable { Wellbeing.load(container.db, today).habits }.getOrNull()
    }
    val r = result ?: return
    InfoCard(
        title = "Habitudes et récupération",
        subtitle = if (r.findings.isEmpty()) "Pas encore de constat solide : note tes soirées dans le journal." else "${r.findings.size} constat(s) sur tes propres nuits.",
        info = INFO_HABITS,
        colors = colors,
    ) {
        r.findings.forEach { Text(it.describe(), color = colors.textPrimary, fontSize = 13.sp) }
        // Habitude jamais notée « avec » (ex. alcool si tu n'en bois pas) : rien à afficher.
        r.progress.filter { it.withNights > 0 }.forEach { p ->
            if (!p.ready) Text("${p.habit.label} : ${p.withNights}/${HabitInsights.MIN_NIGHTS} soirées avec, ${p.withoutNights}/${HabitInsights.MIN_NIGHTS} sans", color = colors.textSecondary, fontSize = 12.sp)
        }
    }
}

internal val INFO_FRESHNESS = """
    À quoi ça sert : savoir si tes jambes sont prêtes pour une séance de qualité après la muscu, sans rien saisir.
    Comment lire : une séance de jambes lourde ou de gros volume charge la zone 2 jours ; un exercice repris après 3 semaines, 3 jours (courbatures plus fortes) ; une séance modérée ou le padel, 1 jour. Des courbatures fortes notées dans le journal prolongent d'un jour.
    Quoi viser : footing possible dès le lendemain ; fractionné, seuil ou course quand les jambes sont fraîches. Le même jour, muscu après la séance clé, au moins 6 h plus tard.
    D'où ça vient : force et puissance restent réduites 48 h après des séries à l'échec (Morán-Navarro 2017) ; la course rapide est dégradée 24 à 48 h après des dommages musculaires (méta-analyse de Burt, Doma et Connor, 2022), mesurés après des exercices excentriques plutôt qu'une séance de force classique. Aucune étude ne donne de délai par muscle : c'est une estimation, ton ressenti prime.
""".trimIndent()

internal val INFO_HABITS = """
    À quoi ça sert : voir, sur tes propres nuits, si une habitude de la veille (caféine à moins de 9 h du coucher, repas tardif, écrans, alcool) va avec une VFC ou un sommeil différents.
    Comment lire : chaque nuit est comparée à ta moyenne des 28 nuits précédentes, en tenant compte de l'entraînement de la veille. Un constat n'apparaît qu'avec au moins 10 soirées avec et 10 sans, et un écart qui dépasse le hasard.
    Quoi viser : une association n'est pas une cause. Pour vérifier, essaie 2 semaines sans l'habitude, puis 2 semaines avec.
    D'où ça vient : la VFC varie de 10 à 20 % d'un jour à l'autre (Buchheit 2014), d'où le besoin de nombreuses nuits. Un café se boit au moins 9 h avant le coucher pour ne pas gêner le sommeil (méta-analyse Gardiner 2023).
""".trimIndent()

/**
 * Lecture de COROS : « Récupérer ma séance », « tirer pour rafraîchir » et ouverture de l'app ([auto]).
 * Matin pas encore lu aujourd'hui (check-in planifié pas encore passé), ou lu sans la nuit (montre synchronisée après le
 * check-in) : lecture du check-in, puis page du ressenti.
 * Séances d'hier et d'aujourd'hui (comme la tâche du soir : RPE, fiche, tours) : la nouvelle s'ouvre sur sa page RPE.
 * Relit aussi la récup, la charge, la forme et les prédictions (elles bougent après une séance).
 */
class QuickPull(private val container: AppContainer, private val context: android.content.Context) {
    var pulling by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    /** Pages à ouvrir après la lecture : ressenti du matin (journal), puis RPE de la nouvelle séance. */
    var toOpen by mutableStateOf<List<String>>(emptyList())

    fun pull() = pull(auto = false)

    /** Ouverture de l'app ou retour au premier plan : au plus une lecture toutes les 5 min, sans « Rien de nouveau ». */
    fun auto() {
        val now = System.currentTimeMillis()
        if (pulling || now - lastAuto < AUTO_GAP_MS) return
        lastAuto = now
        pull(auto = true)
    }

    private fun pull(auto: Boolean) {
        if (pulling) return
        pulling = true
        if (!auto) message = null
        // Portée de l'app : la lecture aboutit même si l'écran change.
        container.appScope.launch {
            try {
                // COROS pas connecté : l'accueil le signale déjà, pas de lecture automatique vouée à l'échec.
                if (auto && !runCatchingCancellable { container.corosAuth.hasSession() }.getOrDefault(false)) return@launch
                val today = LocalDate.now().toString()
                val routes = mutableListOf<String>()
                // Matin pas encore lu, ou lu avant que la montre ait envoyé la nuit à COROS : relu.
                val check = container.db.dailyChecks().get(today)
                val nightToRead = check == null || check.summary.contains(com.timot.coroscoach.agent.Readiness.NIGHT_MISSING)
                val morning = container.settings.current().checkInEnabled && nightToRead &&
                    runCatchingCancellable { com.timot.coroscoach.work.CheckInFlow.readOnOpen(context, container) }.getOrDefault(false)
                if (morning && container.db.wellness().get(today) == null) routes += "journal"
                val scan = runCatchingCancellable { com.timot.coroscoach.work.DebriefFlow.scanNew(context, container, notify = false) }.fold(
                    onSuccess = { news ->
                        news.maxByOrNull { it.date }?.let {
                            routes += if (com.timot.coroscoach.agent.StrengthParser.isStrength(it)) "strength?date=${it.date}" else "debrief/${it.labelId}"
                        }
                        when {
                            news.size > 1 -> "${news.size} nouvelles séances : les autres sont à traiter ci-dessous."
                            news.isNotEmpty() || morning || auto -> null
                            else -> "Rien de nouveau. Synchronise d'abord ta montre avec l'app COROS."
                        }
                    },
                    onFailure = { FriendlyError.of(it.message) },
                )
                toOpen = routes
                // Matin tout juste lu : récup et charge déjà à jour.
                val now = if (morning) null else runCatchingCancellable { com.timot.coroscoach.work.TodayRefresh.run(container) }.getOrNull()
                message = listOfNotNull(scan, now?.takeIf { !auto }?.let(com.timot.coroscoach.work.TodayRefresh::describe)).joinToString(" ").ifEmpty { null }
            } finally {
                pulling = false
            }
        }
    }

    private companion object {
        const val AUTO_GAP_MS = 5 * 60_000L

        /** Pour tout le processus : une rotation ou un aller-retour rapide ne relit pas COROS. */
        var lastAuto = 0L
    }
}

/** Une lecture par écran d'accueil, partagée entre le bouton et le geste « tirer pour rafraîchir ». */
@Composable
fun rememberQuickPull(container: AppContainer): QuickPull {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    return remember(container) { QuickPull(container, context) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickPulls(pull: QuickPull) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            OutlinedButton(enabled = !pull.pulling, onClick = pull::pull) { Text(if (pull.pulling) "Lecture de COROS…" else "Récupérer ma séance") }
        }
        pull.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
