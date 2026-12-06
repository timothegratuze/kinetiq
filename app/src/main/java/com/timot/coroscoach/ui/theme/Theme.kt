package com.timot.coroscoach.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/*
 * Identité KINÉTIQ « Calme premium » (docs/design.md) : fond noir OLED, cartes à peine relevées, un seul accent
 * (Craie) sur de petites surfaces, une couleur par domaine, chiffres à chasse fixe, mouvement bref et facultatif.
 */

/** Couleurs KINÉTIQ. Les écrans passent par `MaterialTheme.colorScheme` ; ces jetons servent aux domaines et statuts. */
object KColors {
    /** Noir pur : pixels OLED éteints. */
    val Background = Color(0xFF000000)
    val SurfaceLow = Color(0xFF0B0B0D)
    /** Cartes : légèrement relevées pour limiter les traînées au défilement. */
    val Surface = Color(0xFF121316)
    val SurfaceHigh = Color(0xFF1B1C20)
    val SurfaceHighest = Color(0xFF25272C)
    val Divider = Color(0xFF2A2C32)
    /** Bordures des champs et boutons : contraste ≥ 3:1 sur les cartes (WCAG 1.4.11). */
    val Outline = Color(0xFF737782)
    val Text = Color(0xFFECECEE)
    /** Texte secondaire : 7,6:1 sur une carte. */
    val TextMuted = Color(0xFFA3A6AE)
    /** Axes et graduations des graphiques : ≥ 4,5:1 sur une carte. */
    val TextFaint = Color(0xFF8C9099)

    /** Accent unique « Craie » : bouton plein, sélection, focus. Petites surfaces seulement ; texte noir dessus. */
    val Accent = Color(0xFFEDE6D6)
    val OnAccent = Color(0xFF000000)

    /** Domaines. */
    val Force = Color(0xFFFF8FB0)
    val Endurance = Color(0xFF5CC8F0)
    /** Nuances d'Endurance pour distinguer les sports dans un même graphique (vélo, natation). */
    val EnduranceSoft = Color(0xFFA6E3F7)
    val EnduranceDeep = Color(0xFF3A93C8)
    val Recovery = Color(0xFF5ED6A0)
    val Sleep = Color(0xFFA990FF)
    val Load = Color(0xFFFFA25C)

    /** Statuts des contributeurs (toujours accompagnés d'un libellé). */
    val Optimal = Recovery
    val Fair = Color(0xFFB9BCC4)
    val Attention = Color(0xFFF4C152)
    val Alert = Color(0xFFFF6E6E)
}


private val Colors = darkColorScheme(
    primary = KColors.Accent,
    onPrimary = KColors.OnAccent,
    // Bulle de l'athlète, encarts « à soi » : brun chaud très sombre, la Craie en filigrane.
    primaryContainer = Color(0xFF2B2822),
    onPrimaryContainer = Color(0xFFF4EEE2),
    inversePrimary = Color(0xFF5E5848),
    secondary = KColors.Fair,
    onSecondary = KColors.OnAccent,
    // Indicateur de navigation et puce sélectionnée : Craie, texte noir.
    secondaryContainer = KColors.Accent,
    onSecondaryContainer = KColors.OnAccent,
    // « À valider », en attente : ambre.
    tertiary = KColors.Attention,
    onTertiary = KColors.OnAccent,
    tertiaryContainer = Color(0xFF2A2416),
    onTertiaryContainer = Color(0xFFF7E7C0),
    error = KColors.Alert,
    onError = KColors.OnAccent,
    errorContainer = Color(0xFF3A1A1C),
    onErrorContainer = Color(0xFFFFDAD7),
    background = KColors.Background,
    onBackground = KColors.Text,
    surface = KColors.Background,
    onSurface = KColors.Text,
    surfaceVariant = KColors.SurfaceHigh,
    onSurfaceVariant = KColors.TextMuted,
    // Pas de teinte d'élévation : les paliers de surface suffisent.
    surfaceTint = Color.Transparent,
    surfaceDim = KColors.Background,
    surfaceBright = KColors.SurfaceHighest,
    surfaceContainerLowest = KColors.Background,
    surfaceContainerLow = KColors.SurfaceLow,
    surfaceContainer = KColors.Surface,
    surfaceContainerHigh = KColors.SurfaceHigh,
    surfaceContainerHighest = KColors.SurfaceHighest,
    outline = KColors.Outline,
    outlineVariant = KColors.Divider,
    inverseSurface = KColors.Text,
    inverseOnSurface = KColors.Background,
    scrim = Color(0xCC000000),
)

private val Base = Typography()

/** Police système (Roboto) : titres légers, chiffres héros fins, libellés à peine espacés. */
private val Type = Base.copy(
    displaySmall = Base.displaySmall.copy(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Light, fontFeatureSettings = "tnum"),
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.Light),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.Normal),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Normal),
)

/** Valeur d'une tuile : chiffres à chasse fixe pour éviter les sauts. */
val NumberStyle = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")

/** Chiffre héros (prédiction, compte à rebours, score) : grand, fin, à chasse fixe. */
val HeroNumberStyle = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Light, fontFeatureSettings = "tnum")

/** Surtitre de section, en capitales : il remplace le titre de la section, jamais au-dessus d'un autre titre. */
val OverlineStyle = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.em)

/** Espacements (grille de 4 dp). */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp

    /** Marge latérale des écrans. */
    val screen = l
    /** Écart entre deux cartes. */
    val cardGap = m
    /** Intérieur d'une carte. */
    val cardH = xl
    val cardV = l
    /** Cible tactile minimale. */
    val touch = 48.dp
}

/** Formes. */
object KShapes {
    val card = RoundedCornerShape(20.dp)
    val tile = RoundedCornerShape(16.dp)
    val field = RoundedCornerShape(12.dp)
    val pill = CircleShape
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    /** Bulles de discussion : coin pointé vers l'auteur (athlète à droite, coach à gauche). */
    val bubbleMine = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
    val bubbleCoach = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
}

private val MaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = KShapes.field,
    medium = KShapes.tile,
    large = KShapes.card,
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Mouvement : durées brèves, plafonnées à 250 ms. Compose applique déjà l'échelle des animations du système ; avec
 * le réglage « supprimer les animations » (échelle 0), les transitions sont en plus retirées (coupe franche).
 */
@Immutable
class Motion(val scale: Float) {
    val enabled: Boolean get() = scale > 0f

    /** Durée en ms, plafonnée (l'échelle système est appliquée par Compose). */
    fun duration(ms: Int): Int = ms.coerceIn(0, MAX_MS)

    fun <T> spec(ms: Int = BASE_MS, easing: Easing = Standard): FiniteAnimationSpec<T> =
        if (enabled) tween(duration(ms), easing = easing) else snap()

    /** Changement d'écran : fondu enchaîné bref, ou coupe franche sans animation. */
    fun enter(): EnterTransition = if (enabled) fadeIn(spec()) else EnterTransition.None
    fun exit(): ExitTransition = if (enabled) fadeOut(spec()) else ExitTransition.None

    companion object {
        const val FAST_MS = 120
        const val BASE_MS = 200
        const val MAX_MS = 250
        val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

        /** Échelle « Durée d'animation » du système (0 si l'utilisateur a supprimé les animations). */
        fun systemScale(context: Context): Float =
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f).coerceAtLeast(0f)
    }
}

val LocalMotion = staticCompositionLocalOf { Motion(1f) }

@Composable
fun KinetiqTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val motion = remember(context) { Motion(Motion.systemScale(context)) }
    CompositionLocalProvider(LocalMotion provides motion) {
        MaterialTheme(colorScheme = Colors, typography = Type, shapes = MaterialShapes, content = content)
    }
}
