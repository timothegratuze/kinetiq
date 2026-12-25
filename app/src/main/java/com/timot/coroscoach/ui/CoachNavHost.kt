package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import com.timot.coroscoach.ui.theme.LocalMotion
import androidx.compose.ui.unit.dp
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private data class TopLevel(val route: String, val label: String, val icon: ImageVector)

private val topLevels = listOf(
    TopLevel("conversations", "Aujourd'hui", Icons.Filled.Home),
    TopLevel("plan", "Plan", Icons.Filled.CalendarMonth),
    TopLevel("dashboard", "Suivi", Icons.Filled.Insights),
    TopLevel("courses", "Courses", Icons.Filled.EmojiEvents),
    TopLevel("profile", "Moi", Icons.Filled.Person),
)

@Composable
fun CoachNavHost(container: AppContainer, deepLink: MutableStateFlow<String?>) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val link by deepLink.collectAsState()
    val scope = rememberCoroutineScope()
    val snackHost = remember { SnackbarHostState() }
    val snack = remember(scope) { Snack(snackHost, scope) }
    // Segment demandé de l'onglet Courses (null : choix automatique) ; un lien « Courses » d'un autre écran ouvre « À venir ».
    var coursesSegment by rememberSaveable { mutableStateOf<String?>(null) }
    fun navigateTop(route: String) {
        nav.navigate(route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    val openRaces = {
        coursesSegment = CoursesSegment.UPCOMING.name
        navigateTop("courses")
    }
    // Discussion ouverte avec un message prérempli, envoyé seulement si l'athlète le valide.
    // Pastille « Coach » : discussion avec les données de l'écran jointes au contexte du coach.
    // [draft] (séance du Plan à modifier) : message prérempli en plus, envoyé seulement si l'athlète le valide.
    fun ask(screen: String, focus: String, draft: String? = null) {
        scope.launch {
            val id = container.runner.newConversation(AgentMode.CHAT, title = "Question · $screen", focus = focus)
            nav.navigate("chat/$id" + draft?.let { "?draft=" + android.net.Uri.encode(it) }.orEmpty())
        }
    }
    val askCoach: (String, String) -> Unit = { screen, focus -> ask(screen, focus) }
    val openDraft: (String) -> Unit = { draft ->
        scope.launch {
            val id = container.runner.newConversation(AgentMode.CHAT)
            nav.navigate("chat/$id?draft=" + android.net.Uri.encode(draft))
        }
    }

    LaunchedEffect(link) {
        link?.let {
            // Ancienne route « races » (notification d'une course) : l'onglet Courses, sur « À venir ».
            // Séance en salle rouverte depuis la notification du repos : un seul écran, pas un second par-dessus.
            if (it == "races") openRaces() else nav.navigate(it) { launchSingleTop = it == "gym" }
            deepLink.value = null
        }
    }

    // Ouverture de l'app (et retour au premier plan) : matin et séance relus ; la page du ressenti ou du RPE s'ouvre.
    val pull = rememberQuickPull(container)
    LifecycleEventEffect(Lifecycle.Event.ON_START) { pull.auto() }
    LaunchedEffect(pull.toOpen) {
        val routes = pull.toOpen
        if (routes.isEmpty()) return@LaunchedEffect
        pull.toOpen = emptyList()
        // Seulement depuis un onglet : une saisie en cours (discussion, débrief…) n'est jamais interrompue.
        if (topLevels.any { it.route == nav.currentDestination?.route }) routes.forEach { nav.navigate(it) }
    }

    CompositionLocalProvider(LocalSnack provides snack) {
    Scaffold(
        // Bandeau sombre (palier de surface le plus haut) : pas de grand aplat clair allumé sur l'OLED.
        snackbarHost = {
            SnackbarHost(snackHost) { data ->
                Snackbar(
                    data,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    actionColor = MaterialTheme.colorScheme.primary,
                )
            }
        },
        bottomBar = {
            if (topLevels.any { it.route == currentRoute }) {
                // Barre noire (pixels éteints) sous un filet ; indicateur Craie, icône noire.
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NavigationBar(containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp) {
                        topLevels.forEach { item ->
                            NavigationBarItem(
                                selected = currentRoute == item.route,
                                onClick = {
                                    nav.navigate(item.route) {
                                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(item.icon, contentDescription = null) },
                                label = { FitLabel(item.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                                    indicatorColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        // Fondu enchaîné bref (200 ms au lieu des 700 ms par défaut), coupe franche si les animations sont supprimées.
        val motion = LocalMotion.current
        NavHost(
            nav,
            startDestination = "conversations",
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            enterTransition = { motion.enter() },
            exitTransition = { motion.exit() },
            popEnterTransition = { motion.enter() },
            popExitTransition = { motion.exit() },
        ) {
            composable("conversations") {
                ConversationsScreen(
                    container,
                    pull,
                    openChat = { nav.navigate("chat/$it") },
                    openSettings = { nav.navigate("settings") },
                    openData = { nav.navigate("data") { launchSingleTop = true } },
                    openJournal = { nav.navigate("journal") },
                    openDebrief = { nav.navigate("debrief/$it") },
                    openStrength = { nav.navigate("strength?date=$it") },
                    openRaces = openRaces,
                    openStarter = { nav.navigate("start/${it.kind}") },
                    openAllConversations = { nav.navigate("conversations/all") },
                    openDashboard = {
                        nav.navigate("dashboard") {
                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
            composable("conversations/all") {
                AllConversationsScreen(container, onBack = { nav.popBackStack() }, openChat = { nav.navigate("chat/$it") })
            }
            composable("start/{mode}") { entry ->
                StarterScreen(
                    container,
                    mode = AgentMode.fromKind(entry.arguments?.getString("mode").orEmpty()),
                    onBack = { nav.popBackStack() },
                    // Le lanceur laisse la place à la discussion : « retour » ramène à l'accueil.
                    onStarted = { id -> nav.navigate("chat/$id") { popUpTo("conversations") } },
                    openData = { nav.navigate("data") { launchSingleTop = true } },
                )
            }
            composable(
                "chat/{id}?draft={draft}",
                arguments = listOf(
                    navArgument("id") { type = NavType.LongType },
                    navArgument("draft") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                ChatScreen(
                    container,
                    conversationId = entry.arguments!!.getLong("id"),
                    onBack = { nav.popBackStack() },
                    initialDraft = entry.arguments?.getString("draft"),
                    openData = { nav.navigate("data") { launchSingleTop = true } },
                )
            }
            composable("plan") {
                PlanScreen(
                    container,
                    openChat = { nav.navigate("chat/$it") },
                    openRaces = openRaces,
                    onAskCoach = askCoach,
                    onAskSession = { focus, draft -> ask("Plan", focus, draft) },
                    openWeek = { nav.navigate("week") },
                    openCreatePlan = { nav.navigate("start/${AgentMode.PLAN.kind}") },
                    openRecords = { nav.navigate("strength/records") { launchSingleTop = true } },
                    openSettings = { nav.navigate("settings") },
                )
            }
            composable("dashboard") {
                DashboardScreen(
                    container, openDraft, askCoach,
                    openStrength = { nav.navigate("strength") },
                    openStrengthDate = { date -> nav.navigate("strength?date=$date") },
                    openRecords = { nav.navigate("strength/records") },
                    openSettings = { nav.navigate("settings") },
                )
            }
            composable(
                "strength?date={date}",
                arguments = listOf(navArgument("date") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry ->
                StrengthSessionScreen(
                    container,
                    onBack = { nav.popBackStack() },
                    openRecords = { nav.navigate("strength/records") { launchSingleTop = true } },
                    initialDate = entry.arguments?.getString("date"),
                )
            }
            composable("gym") {
                GymScreen(
                    container,
                    onBack = { nav.popBackStack() },
                    openRecords = { nav.navigate("strength/records") { launchSingleTop = true } },
                    openEntry = { nav.navigate("strength") { launchSingleTop = true } },
                )
            }
            composable("strength/records") {
                StrengthRecordsScreen(container, onBack = { nav.popBackStack() }, openSession = { nav.navigate("strength") { launchSingleTop = true } })
            }
            composable("courses") {
                CoursesScreen(
                    container,
                    segment = coursesSegment?.let { s -> CoursesSegment.entries.firstOrNull { it.name == s } },
                    onSegment = { coursesSegment = it.name },
                    openChat = { nav.navigate("chat/$it") },
                    openDebrief = { nav.navigate("debrief/$it") },
                    openDraft = openDraft,
                    onAskCoach = askCoach,
                )
            }
            composable("profile") {
                ProfileScreen(container, openRaces = openRaces, openSettings = { nav.navigate("settings") }, onAskCoach = askCoach, openDraft = openDraft)
            }
            composable("settings") { SettingsScreen(container, openDebug = { nav.navigate("debug") }, onBack = { nav.popBackStack() }) }
            composable("debug") { DebugScreen(container, onBack = { nav.popBackStack() }) }
            composable("data") { DataSentScreen(container, onBack = { nav.popBackStack() }) }
            composable("debrief/{labelId}") { entry ->
                DebriefScreen(
                    container,
                    labelId = entry.arguments?.getString("labelId").orEmpty(),
                    onBack = { nav.popBackStack() },
                    openChat = { nav.navigate("chat/$it") },
                    // Analyse lancée : la discussion remplace le débrief, « retour » ramène là où on était avant.
                    onAnalyzed = { id -> nav.navigate("chat/$id") { popUpTo("debrief/{labelId}") { inclusive = true } } },
                )
            }
            composable("week") {
                WeekBriefScreen(
                    container,
                    onBack = { nav.popBackStack() },
                    openChat = { nav.navigate("chat/$it") },
                    onSent = { id -> nav.navigate("chat/$id") { popUpTo("week") { inclusive = true } } },
                    openCreatePlan = { nav.navigate("start/${AgentMode.PLAN.kind}") },
                )
            }
            composable("journal") {
                JournalScreen(container, onBack = { nav.popBackStack() }, openChat = { nav.navigate("chat/$it") })
            }
        }
    }
    }
}
