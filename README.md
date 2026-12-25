# KINÉTIQ

Coach Android pour l'athlète hybride : il arbitre entre musculation lourde et course à pied (préparer un 10 km ou un semi en gardant ses charges en squat et deadlift).

Branché sur une montre COROS, il lit tes données (activités, sommeil, VFC, récupération, charge, calendrier), discute avec toi et modifie ton programme dans COROS, toujours après ta validation d'un tap. KINÉTIQ hérite de Cap, coach d'endurance pour COROS (course, trail, vélo).

- **COROS officiel** : serveur MCP officiel (OAuth 2.1), sans API non documentée.
- **IA au choix** : Gemini par défaut, MiMo en secours si le quota est épuisé.
- **Pas de serveur** : tout tourne sur le téléphone, secrets chiffrés (Tink + Android Keystore). Le contexte du coach part au fournisseur d'IA, seulement après ton accord (*Réglages → Données envoyées*).
- **IA économe** : ce qui peut se faire avec des règles locales se fait sans IA.

## Ce que fait l'app

- **Chaque matin** : check-in (récupération, VFC, sommeil, FC repos) et météo du jour.
- **À la salle** : tes séances types, avec les charges du jour calculées d'après tes dernières séances, minuteur de repos, records.
- **Après une séance** de course ou de vélo : débrief avec ton ressenti, analyse par le coach à la demande.
- **La veille d'une séance clé** : météo du créneau (chaleur, pluie, vent).
- **Autour d'une course** : repérage dans le calendrier COROS, affûtage, briefing, résultats.
- **Chaque semaine et chaque mois** : bilan (volume, charge, conformité au plan, sommeil) et ajustements.
- **À tout moment** : chat avec le coach et suivi calculé sans IA (charge, intensité, muscu).
- **En option** : agenda du téléphone en lecture seule, widget, modèle personnel d'anomalie de FC.

Pour aller plus loin :
- [docs/fonctionnement.md](docs/fonctionnement.md) : vue d'ensemble avec schémas.
- [docs/reference.md](docs/reference.md) : comportement détaillé, coûts IA, tâches de fond, sécurité, limites, architecture.

## Mise en route

**Prérequis**
- Android 9 ou plus récent et un compte COROS.
- Une clé API Gemini ([aistudio.google.com/apikey](https://aistudio.google.com/apikey)), facturation activée : sur le palier payant, tes données de santé ne servent pas à entraîner les modèles.
- Facultatif : une clé MiMo de secours.
- Pour compiler : JDK 17 et la plateforme Android 37.2.

**Installation**
```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```
Le build release est signé avec les clés de `../kinetiq-keys/` (ou `-Pkinetiq.signing=<dossier>`). Pour développer : `./gradlew installDebug`.

**Configuration** (*Moi → Réglages*)
1. **COROS** : choisis la région, puis *Connecter COROS*.
2. **Gemini** : colle la clé, puis *Tester*.
3. **Données envoyées** : lis ce qui part au fournisseur d'IA et accepte l'envoi, sans quoi le coach ne répond pas. Active *Analyses automatiques* pour recevoir check-in, débriefs et bilans sans ouvrir l'app.
4. **Météo** : cherche ta ville (Paris par défaut).
5. **Profil** : dans un chat, demande au coach de construire ton profil à partir de tes données COROS.

Une sauvegarde de Cap s'importe telle quelle. Les exports vont dans `Téléchargements/Kinetiq/`.

## Modèle personnel d'anomalie de FC (optionnel)

Il compare la FC réelle d'une sortie à la FC attendue selon l'allure ajustée du dénivelé, la distance, la température, la charge récente et la muscu. Aucun poids entraîné n'est dans le dépôt : sans modèle, l'app compile un stub neutre.

1. Exporte ton archive Strava.
2. Exécute [colab/kinetiq_personal_ml.ipynb](colab/kinetiq_personal_ml.ipynb) dans Google Colab avec cette archive.
3. Place le `LocalHrAnomalyModel.kt` téléchargé dans `app/src/localModel/java/com/timot/coroscoach/agent/` et `LocalHrAnomalyModelTest.kt` dans `app/src/localModelTest/java/com/timot/coroscoach/agent/` (dossiers ignorés par Git ; un ancien test ne compile plus avec un nouveau modèle).
4. Recompile : le build bascule seul sur ton modèle.

Détail : [référence](docs/reference.md#modèle-ml-personnel-anomalie-fc-hors-git).

## Développement

```bash
./gradlew ci                               # tests, lint et build release : ce que vérifie la CI
./gradlew -Pkinetiq.noLocalModel=true ci   # build public, sans modèle personnel
./gradlew testDebugUnitTest                # tests unitaires
```

Le code est dans `app/src/main/java/com/timot/coroscoach/` (`applicationId` : `com.timot.kinetiq`) :
- `auth/` : connexion COROS (OAuth, PKCE).
- `mcp/` : client du serveur MCP COROS.
- `llm/` : fournisseurs IA et routage entre modèles.
- `agent/` : coach, outils locaux et règles sans IA.
- `weather/` : météo Open-Meteo.
- `data/` : réglages, secrets, sauvegarde, base Room.
- `work/` : tâches de fond.
- `ui/`, `widget/` : écrans Compose et widget.

Stack, choix techniques et liste des tests : [référence](docs/reference.md#architecture).

## Dépannage

- **Réseau indisponible** : Android coupe le réseau en arrière-plan ; l'app relance la requête au retour au premier plan.
- **Quota Gemini épuisé (429) ou solde à 0 $ (402)** : active la facturation dans AI Studio, ou ajoute une clé MiMo de secours.
- **Données absentes ou en retard** : synchronise la montre dans l'app COROS, l'app ne voit que le cloud COROS.
- **COROS déconnecté** : *Réglages → Connexions et clés → Connecter COROS*. Tes données locales sont conservées.

Autres cas : [référence](docs/reference.md#dépannage).

## Licence

[MIT](LICENSE).
