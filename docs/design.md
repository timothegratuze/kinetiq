# KINÉTIQ — direction visuelle « Calme premium »

Statut : **validée le 1er décembre 2026** (accent Craie). Source des jetons : `app/src/main/java/com/timot/coroscoach/ui/theme/Theme.kt`.

## 1. Produit (rappel)

- **Pour qui :** un athlète hybride, seul utilisateur de l'app, qui fait de la musculation lourde et de la course.
- **Quand :** le matin pour savoir quoi faire, juste après une séance pour la saisir, le soir pour ajuster. Écran consulté vite, souvent à la lumière du jour ou dans le noir.
- **Ce que l'app fait :** coach local, sans serveur. Il lit COROS, arbitre la musculation et la course, puis propose la séance du jour.
- **Mode d'écran (Impeccable) :** *Operate*. Lisibilité, constance et gestes Android natifs passent avant l'expression. La marque vit dans les détails.
- **Plateforme :** Android, Jetpack Compose, Material 3. Thème **sombre permanent**. Aucune couleur dynamique (Material You), pour garder une palette stable.

## 2. Principes

1. **Le noir est le support.** Fond `#000000` : les pixels OLED restent éteints. Le contenu vit dans des cartes à peine relevées.
2. **La couleur porte un sens, jamais une décoration.** Chaque teinte appartient à un domaine (Force, Endurance, Récupération, Sommeil, Charge) ou à un statut. L'interface reste neutre.
3. **Un seul accent, sur de petites surfaces.** L'accent marque l'action principale, la sélection et le focus, sans jamais remplir un grand aplat.
4. **Le chiffre d'abord.** Les valeurs clés sont en grand, à chasse fixe et en graisse légère. Les libellés restent petits et discrets.
5. **Le calme est une économie.** Aucune boucle, aucun flou, aucun Lottie. Les transitions sont brèves (250 ms au plus). Avec le réglage « supprimer les animations », l'état change instantanément.

## 3. Signature KINÉTIQ

- **Accent unique : « Craie » `#EDE6D6`.** Un ivoire chaud remplace le bleu de Cap. Il sert au bouton plein, à l'indicateur de navigation, aux puces sélectionnées, aux interrupteurs et au focus. Le texte posé dessus est noir.
- **Le duo Force × Endurance est la marque.** Le monogramme « K » associe un trait Force (rose) et un trait Endurance (cyan) sur une hampe craie. Le duo n'apparaît qu'aux endroits identitaires (icône, écran de démarrage, widget) et dans les visuels d'arbitrage.
- **Mot-symbole :** `KINÉTIQ` en capitales, interlettrage large (+12 %), graisse moyenne. L'accent du É est conservé.

## 4. Couleurs

### Surfaces (neutres graphite, légèrement chaudes)

| Jeton | Valeur | Rôle Material 3 | Usage |
|---|---|---|---|
| `Background` | `#000000` | background, surface, surfaceContainerLowest | Fond d'écran, barre de navigation (sous un filet `Divider`), barres système |
| `SurfaceLow` | `#0B0B0D` | surfaceContainerLow | Feuilles basses, zones calmes |
| `Surface` | `#121316` | surfaceContainer | **Cartes** (relevées) |
| `SurfaceHigh` | `#1B1C20` | surfaceContainerHigh, surfaceVariant | Champs, bulles, tuiles imbriquées |
| `SurfaceHighest` | `#25272C` | surfaceContainerHighest | Menus, dialogues, piste des jauges |
| `Divider` | `#2A2C32` | outlineVariant | Filets entre lignes |
| `Outline` | `#737782` | outline | Bordure des champs et des boutons (≥ 3:1 sur les cartes) |
| `Text` | `#ECECEE` | onSurface | Texte principal (15,8:1 sur carte) |
| `TextMuted` | `#A3A6AE` | onSurfaceVariant | Texte secondaire (7,6:1 sur carte) |

### Domaines

| Jeton | Valeur | Contraste sur carte | Sens |
|---|---|---|---|
| `Force` | `#FF8FB0` | 8,7:1 | Musculation : charge des groupes, séances de force |
| `Endurance` | `#5CC8F0` | 9,7:1 | Course et natation : volume, allures |
| `Recovery` | `#5ED6A0` | 10,3:1 | VFC, FC de repos (conservé) |
| `Sleep` | `#A990FF` | 7,2:1 | Sommeil (conservé) |
| `Load` | `#FFA25C` | 9,4:1 | Charge d'entraînement globale (conservé) |

Nuances d'Endurance pour séparer les sports dans un même graphique : `EnduranceSoft` `#A6E3F7` (vélo), `EnduranceDeep` `#3A93C8` (natation, 5,5:1). Les zones d'intensité vont du frais au chaud : facile `Endurance`, modéré `Attention`, dur `Alert`.

### Statuts

| Jeton | Valeur | Usage |
|---|---|---|
| `Optimal` | = `Recovery` | Contributeur au vert |
| `Fair` | `#B9BCC4` | Neutre : ni bon ni mauvais (gris clair au lieu du bleu de Cap) |
| `Attention` | `#F4C152` | À surveiller |
| `Alert` | `#FF6E6E` | Alerte, erreur |

Règles d'usage :
- une teinte de domaine colore un **libellé, un trait, une jauge ou un point**, jamais le fond d'une carte ;
- une teinte en aplat se limite à 10 % (alpha) sur une carte, par exemple pour la piste d'une jauge ;
- les graphiques n'utilisent que ces jetons : grille `Divider`, graduations `TextFaint` `#8C9099` (5,8:1), séries aux couleurs des domaines (VFC et FC de repos en Récupération, sommeil en Sommeil, charge en Charge, prédiction et allures en Endurance, muscu en Force) ;
- une décision en attente (« À valider », objectif suggéré) est en ambre `Attention` : c'est le rôle `tertiary`, pour que la Craie reste l'unique action principale.

### Rôles Material 3

- `primary` = Craie, `onPrimary` = noir : bouton plein, interrupteur, focus, onglet actif.
- `secondaryContainer` = Craie : indicateur de navigation et puce sélectionnée. Ne jamais l'employer comme fond de carte (`surfaceContainerHigh` à la place).
- `primaryContainer` `#2B2822`, `tertiaryContainer` `#2A2416`, `errorContainer` `#3A1A1C` : encarts sombres teintés, texte ≥ 12:1.
- `surfaceTint` transparent : pas de voile d'élévation.

## 5. Typographie

Police système (Roboto) : aucun fichier de police à embarquer, rendu net, taille qui suit le réglage système (sp).

| Rôle | Réglage | Usage |
|---|---|---|
| `displaySmall` | 36 sp, Light, `tnum` | Chiffre héros (score du jour, temps de course) |
| `headlineMedium` | 28 sp, Light | Titre d'écran |
| `headlineSmall` / `titleLarge` | Normal | Titre de bloc |
| `titleMedium` | Medium | En-tête de carte repliable |
| `bodyLarge` / `bodyMedium` | Normal | Texte courant |
| `labelMedium` | Medium, +4 % | Libellés |
| `OverlineStyle` / `SectionTitle` | 11 sp, Medium, capitales, +10 % | Titre de section (« CONNEXIONS », « PROFIL ATHLÈTE ») : il **remplace** le titre, jamais posé au-dessus d'un autre titre |
| `HeroNumberStyle` | 36 sp, Light, `tnum` | Chiffre héros : prédiction, compte à rebours |
| `NumberStyle` | 22 sp, Medium, `tnum` | Valeur de tuile |

## 6. Espacements (grille de 4 dp)

`Space.xxs 2` · `xs 4` · `s 8` · `m 12` · `l 16` · `xl 20` · `xxl 24` · `xxxl 32`

- Marge d'écran : 16 dp. Écart entre cartes : 12 dp.
- Intérieur de carte : 20 dp à l'horizontale, 16 dp à la verticale. Écart entre tuiles : 8 dp.
- Cible tactile : **48 dp au minimum**, avec 8 dp entre deux cibles.

## 7. Formes

| Jeton | Rayon | Usage |
|---|---|---|
| `KShapes.card` | 20 dp | Cartes, blocs (`MaterialTheme.shapes.large`) |
| `KShapes.tile` | 16 dp | Tuiles (`shapes.medium`) |
| `KShapes.field` | 12 dp | Champs, puces, encarts imbriqués (`shapes.small`) |
| `KShapes.bubbleMine` / `bubbleCoach` | 16 dp, coin de 4 dp vers l'auteur | Bulles de discussion |
| `KShapes.pill` | 50 % | Boutons, jauges, indicateur de navigation |
| `Shapes.sheet` | 28 dp (haut) | Feuilles et dialogues |

Élévation : tonale seulement (paliers de surface). Aucune ombre, invisible sur du noir de toute façon.

## 8. Mouvement

| Jeton | Durée | Courbe | Usage |
|---|---|---|---|
| `Motion.fast` | 120 ms | standard | Changement d'état (puce, interrupteur) |
| `Motion.base` | 200 ms | standard | Changement d'écran (fondu enchaîné) |
| `Motion.max` | 250 ms | — | Plafond absolu |

- Navigation : fondu enchaîné de 200 ms, à la place du fondu de 700 ms par défaut de Navigation Compose.
- Le réglage Android « supprimer les animations » (échelle de durée des animateurs à 0) donne 0 ms : le changement est instantané.
- Interdits : `infiniteRepeatable`, indicateurs indéterminés qui tournent hors d'un chargement réel, `RenderEffect`/flou, Lottie, parallaxe.

## 9. Énergie (exigences vérifiables)

- Fond `#000000` partout : écran, fenêtre de démarrage, widget, icône.
- Aucune animation en boucle et aucun flou (vérifiable par recherche dans le code).
- L'accent et les teintes vives ne remplissent que de petites surfaces : boutons, puces, traits, points.
- Widget Glance : même politique de mise à jour qu'aujourd'hui (`updatePeriodMillis = 0`, mises à jour poussées par l'app).

## 10. Identité

- **Icône adaptative :** fond `#000000` et monogramme « K » (hampe craie, traits Force et Endurance). Version monochrome pour les icônes thématiques.
- **Écran de démarrage (Android 12 et plus) :** fond noir et icône statique, sans animation.
- **Widget :** fond noir, cartes `Surface`, texte `Text`/`TextMuted`, accents de domaine. Palette fixe, sans couleur dynamique.

## 11. Accessibilité

- Texte : contraste d'au moins 4,5:1 (le secondaire atteint 7,6:1 sur une carte). Composants et bordures : au moins 3:1.
- Cibles de 48 dp, `contentDescription` sur les icônes seules, rôles sémantiques sur les lignes cliquables.
- Pas d'information portée par la couleur seule : chaque statut a aussi un libellé.
- Taille de police système jusqu'à 1,3 : aucune troncature des libellés clés.
