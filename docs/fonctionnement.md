# KINÉTIQ — fonctionnement complet

Vue d'ensemble des fonctionnalités. KINÉTIQ (fork de Cap) est une appli Android personnelle de coaching d'endurance (course, trail, vélo, avec la natation, la muscu et le padel pris en compte). Elle lit les données de la montre COROS, applique des règles locales, discute avec toi par IA et modifie ton programme dans COROS après ta validation.

Principes :
- **tout sur le téléphone** : pas de serveur, secrets chiffrés ;
- **IA seulement quand elle apporte quelque chose** : tout ce qui se calcule par des règles se fait sans IA ;
- **rien n'est écrit dans COROS sans ton accord** ;
- **sobre** : 4 réveils programmés par semaine au plus, lectures COROS mises en cache.

---

## 1. Schéma d'ensemble

```mermaid
flowchart LR
    U(["Toi"])

    subgraph PHONE["Téléphone : appli KINÉTIQ"]
        direction TB

        subgraph UI["Écrans"]
            ACC["Aujourd'hui<br/>question au coach, lanceurs, anneau de récup,<br/>état du jour, check-in à la demande,<br/>Récupérer ma séance"]
            JOUR["Journal<br/>ressenti, statut, hier soir"]
            DEB["Débrief<br/>RPE, fiche COROS, tours"]
            PLAN["Plan<br/>calendrier 4 semaines, ravitaillement"]
            SUIVI["Suivi<br/>Forme, Charge, Récup, Volume"]
            MOI["Moi<br/>profil, courses, mémoire, réglages"]
            CHAT["Discussion<br/>réponses du coach, cartes à valider"]
            WID["Widget"]
        end

        subgraph BG["Tâches de fond"]
            CHK["Check-in du matin"]
            SOIR["Tâche du soir, 22 h<br/>séances, séance non faite, courses,<br/>briefing J-2, affûtage, bilan de bloc,<br/>agenda, météo du lendemain"]
            HEB["Semaine<br/>bilan, export, purge"]
            MOIS["Bilan du mois"]
        end

        subgraph LOC["Calculs locaux, sans IA"]
            RULES["Règles du check-in<br/>récup, VFC, sommeil, FC repos,<br/>FC pendant le sommeil"]
            LOAD["Surcharge<br/>pic de séance, Foster, charge COROS,<br/>ratio, monotonie, VFC 7 / 28 nuits"]
            FRESH["Fraîcheur musculaire"]
            HAB["Constats d'habitudes"]
            LAPS["Analyse des tours<br/>découplage, fractionné, foulée,<br/>efficacité"]
            CALC["Hydratation, ravitaillement,<br/>objectif suggéré, trajectoire,<br/>agenda, météo des séances clés,<br/>statut malade / voyage / reprise"]
        end

        subgraph AI["Coach IA"]
            LOOP["Boucle d'agent<br/>consignes fixes + contexte du moment"]
            TR["Outils COROS de lecture"]
            TW["Outils COROS d'écriture<br/>= propositions à valider"]
            TL["Outils locaux<br/>profil, mémoire, courses, bilans,<br/>météo, hydratation, muscu"]
            DEEP["consult_deep_model<br/>tâches complexes"]
        end

        DB[("Stockage local<br/>Room v37 + DataStore<br/>secrets chiffrés Tink / Keystore")]
    end

    subgraph EXT["Services externes"]
        COROS[["COROS MCP officiel<br/>OAuth 2.1"]]
        GEM[["Google Gemini<br/>Flash-Lite, Flash, Argon"]]
        MIMO[["MiMo<br/>secours si quota épuisé"]]
        METEO[["Open-Meteo<br/>gratuit, sans clé"]]
        AGENDA[["Agenda du téléphone<br/>lecture seule, sur option"]]
        NOTIF[["Notifications Android"]]
        FILES[["Fichier choisi<br/>export JSON à la demande"]]
    end

    U -->|"question, lanceurs, plan"| ACC
    U -->|"ressenti, statut, habitudes"| JOUR
    U -->|"RPE, analyse IA ou non"| DEB
    U -->|"valide ou refuse"| CHAT
    U -->|"consulte, ravitaillement, objectif"| SUIVI
    U -->|"profil, courses, réglages"| MOI
    NOTIF -->|"boutons rapides"| U

    ACC --> CHAT
    CHAT --> LOOP
    PLAN -->|"lecture du calendrier"| COROS
    SUIVI -->|"synchro de l'historique"| COROS
    UI --> DB

    CHK -->|"~9 lectures"| COROS
    CHK --> RULES
    RULES -->|"feu vert ou consignes du statut"| NOTIF
    RULES -->|"signal anormal ou douleur"| LOOP
    SOIR -->|"séances, fiches, tours, calendrier"| COROS
    SOIR --> LAPS
    SOIR --> AGENDA
    SOIR --> METEO
    SOIR -->|"briefing de course J-2"| LOOP
    SOIR -->|"RPE, Demain"| NOTIF
    HEB --> LOOP
    HEB --> FILES
    MOIS --> LOOP
    BG --> DB
    LOC --> DB
    WID --> DB

    LOOP -->|"Flash-Lite ou Flash"| GEM
    DEEP -->|"Argon"| GEM
    GEM -.->|"quota épuisé"| MIMO
    LOOP --> TR
    LOOP --> TW
    LOOP --> TL
    LOOP --> DEEP
    TR --> COROS
    TW -->|"seulement après ton tap"| COROS
    TL --> DB
    TL --> METEO
    LOOP -->|"réponse, avis, bilan"| NOTIF
```

---

## 2. Ce que tu peux faire

### Aujourd'hui (accueil)
- **Poser une question au coach** (fonction principale) : le champ en haut ouvre une discussion et envoie tout de suite.
- **Lanceurs** : *Analyse IA* (forme du jour), *Créer un plan*. Message prérempli, replié derrière *Message envoyé au coach* / *Modifier*, avec des trous à compléter pour le plan (la date au calendrier). Les bilans hebdo et du mois arrivent seuls (à la demande : *Réglages → Outils*).
- **Mon check-in** tant que celui du matin n'a pas eu lieu : le journal s'ouvre, enregistrer ton ressenti lance le check-in (décision immédiate). Check-in du matin coupé : *Mon ressenti*, sans check-in.
- **Récupérer ma séance**, dans la carte de la séance du jour : lit COROS (hier et aujourd'hui), demande le RPE ou reprend ton ressenti COROS, lit la fiche et les tours. Relit aussi la récup, la charge du jour, la forme et les prédictions (sans IA) ; si elles ont changé, le coach relit COROS à sa prochaine réponse.
- Voir l'**état du jour** en tête (anneau de récup et phrase d'état), le **sommeil** et le **ratio de charge** COROS en tuiles, les **contributeurs** (VFC, FC repos, charge ressentie durée × RPE, ressenti ; le sommeil n'y est pas répété), les séances à débriefer, la **course proche en carte** (badge, date lisible, nom court, objectif, briefing) et les 3 dernières discussions avec l'**aperçu** de la dernière réponse du coach. La récup affichée est la dernière lue : elle baisse après une séance et remonte ensuite. Récup et charge sont relues à l'ouverture de l'accueil si la dernière lecture date de plus de 3 h. Sommeil, VFC et FC repos sont fixés une fois la nuit passée.
- **Propositions à valider**, sur une ligne à déplier : nouveaux repères COROS (zones à mettre à jour), nouvelle FC max (tour COROS des 120 derniers jours au-dessus de celle du profil, confirmée à 3 bpm près par une autre séance), allures à recaler.
- Carte du **statut** quand un statut est actif : *Je vais mieux*, *Terminer*, *Changer*.

### Journal
- Carte du check-in avec la **récupération la plus récente** et son heure (« Récup 96 % à 14:20 »), comme l'accueil.
- **Ressenti** en trois puces (*En forme*, *Moyen*, *Fatigué / douleur*) ; bloc *Détail — facultatif* : fatigue, courbatures et stress de 1 à 5 (« 1 très bien · 5 très mal »), douleur par interrupteur (champ « Où ? Depuis quand ? » quand il est activé) ; note. *Hier soir — facultatif* et *Historique* sont repliés ; sous *Enregistrer*, « Enregistrer lance le check-in du jour » quand c'est le cas.
- **Statut**, sous la note : malade (nez, gorge), malade (fièvre ou sous le cou), voyage (fuseaux et sens), reprise.
- **Hier soir** : caféine (café, thé, autre) et heure de la dernière prise, repas tardif, écrans au lit, alcool, ou « rien de tout ça ».

### Débrief de séance
- RPE de 1 à 10 en deux rangées de cinq puces, douleur par interrupteur, note ; *Envoyer au coach* ou *Enregistrer sans analyse* (*Enregistrer* seul si le coach a déjà débriefé la séance).
- Fiche COROS (charge, effets aérobie et anaérobie, type, forme, ressenti) et analyse des tours (au km, ou étapes d'une séance structurée), dont la comparaison d'un fractionné avec la dernière séance de même structure.
- Après une course : questionnaire complet (objectif atteint, départ, gestion, nutrition, conditions).

### Semaine prochaine (brief du dimanche)
- Le dimanche à 18 h (charpente active, réglable) : agenda de la semaine qui commence lu une fois, brief préparé, notification avec *Normale*, *Chargée*, *Vacances* ; un toucher ouvre l'écran (aussi depuis la ligne *Semaine prochaine · Préparer le brief* dans Plan, et *Outils → Brief de la semaine* à la demande : un lundi, la semaine du jour).
- Écran : bloc *Cibles de la semaine* en tête (lecture seule ; Argon peut les ajuster en le déclarant), type de semaine, jours de course possibles, agenda relu (retirer, ajouter), *Notes pour le plan*, *Voir le texte exact envoyé* ; chaque modification est gardée tout de suite. Sans charpente active : bouton *Créer un plan*. *Envoyer au coach* : discussion « Semaine du … » en mode plan, génération confiée directement à Argon avec le brief, une fois par semaine ; séances en une carte groupée, chacune vérifiée par le correcteur.
- Sans envoi : la tâche de 22 h du dimanche prépare au besoin et envoie le brief tel quel (premier plan pendant Argon).
- Alerte de volume : quand les 3 dernières semaines sont toutes restées sous 85 % de la cible de la charpente, la notification du dimanche le dit (« Volume sous la cible depuis 3 semaines : 84 km faits pour 114 km visés (74 %) ») et le brief le transmet à Argon, qui ne baisse pas la cible d'office. Rien pendant un statut déclaré (malade, voyage, reprise) ni sur une semaine notée Chargée ou Vacances.

### Plan
- Bloc **Cette semaine** en tête (« n séances sur m faites », barre, durée et charge prévues), puis **charpente** dans un bloc replié (calculée par l'app, voir Calculs locaux) : course visée et modèle, semaine en cours (phase, volume de course, plafond de sortie longue, séances clés, pourquoi ; chiffres ajustés par Argon avec ceux d'origine et la raison), points signalés ; un toucher la déplie, *Toutes les semaines* ouvre le tableau ; la ligne *Semaine prochaine · Préparer le brief* reste visible. Sous chaque semaine du calendrier, sa cible. Après une course qui clôt un bloc, un **brouillon** de la suite (prochaine course A, sinon une base de 4 semaines, récupération en tête) s'affiche avec *Adopter* et *Ignorer*.
- Calendrier COROS des 4 semaines (gardé 3 h, ↻ pour relire ; *4 semaines de plus* lit la tranche suivante à la demande, jusqu'à J+90), groupé par semaine (séances, durée estimée, **charge prévue** en barre et écart à la semaine précédente) puis par jour (*Aujourd'hui*, *Demain*).
- **Jours passés de la semaine** : séances prévues rapprochées des activités (« ✓ Faite », « plus courte », « un autre jour », « ✗ Non faite »).
- **Jour de course** marqué (badge de priorité, objectif) ; séance du jour encadrée ; **toucher une séance** ouvre son détail COROS et, par temps chaud, les allures à ralentir ; les séances d'aujourd'hui et à venir ont les puces *Pourquoi* et *Modifier* (*Modifier* ouvre la discussion préremplie, comme *Demander au coach de la modifier* en carte dépliée) ; la muscu du jour a aussi *Démarrer*.
- **Muscu de la semaine**, sous le titre de la semaine en cours (et des suivantes qui ont déjà une muscu) : « Muscu : 1 faite, 1 prévue sur 3 visées · 1 à placer » (cible des réglages, réduite en semaine de récup, d'affûtage et de récupération).
- **Pourquoi cette séance** (dans la charpente, ou écrite par le coach ou Argon) : semaine de la charpente (n/N, phase, volume visé), but du type de séance d'après son nom (VMA, seuil, allure de course, vitesse, sortie longue, footing en 80/20), allure au seuil de référence pour les séances d'intensité, et la raison donnée à la proposition (retrouvée par l'idInPlan de la réponse COROS, sinon la date et le nom). Reprise dans les données de l'écran envoyées au coach.
- **Échanger avec…** (carte dépliée d'une séance à venir écrite par l'app, coach ou Argon, muscu de la bibliothèque comprise) : choix d'une autre séance connue de la même semaine ; deux nouvelles séances (le contenu de chacune à la date de l'autre), vérifiées par le correcteur, en une carte groupée dans une discussion « Échange du … » ; les anciennes sont à supprimer dans COROS. Une règle bloquante (séance clé la veille d'une course, deux séances clés de suite…) refuse l'échange avec la raison. Redemandé, le même échange rouvre sa carte, sauf si tu l'as refusée en entier : jamais deux cartes pour les mêmes séances. Les séances créées dans l'app COROS ne sont pas échangeables : leur contenu n'est pas lisible.
- **Une couleur par sport** (celles de Suivi : course, vélo, natation, muscu, autre), déduit du nom de la séance ; *séance clé* signalée ; distance, durée et charge lisibles. Natation : durée d'après tes dernières natations, pauses comprises (médiane des 5 dernières sur 90 jours, 3 au moins, signe ≈), car COROS annonce quelques minutes pour 1 km ; l'affichage seul change, pas les calculs de charge.
- **Ravitaillement dans la carte** de chaque séance de 75 min et plus : une ligne (glucides par heure, gels ou bidons, boisson) avec la température prévue sur ton créneau habituel ; un toucher déplie le détail (à préparer, timing, boisson, sodium), *Ajuster* ouvre le calcul complet.

### Suivi (sans IA, 4 ou 8 semaines)
- Cinq onglets, **au doigt** (balayage horizontal) ou par la barre ; glisser sur un graphique y déplace la sélection. Période : puces *4 sem.* / *8 sem.* sous les onglets ; resynchro dans la barre du haut. Sans donnée COROS : « Pas encore de données COROS » et *Lire l'historique*.
- **Chiffre clé en grand** en tête de chaque onglet, puis les autres ; une ligne de verdict par carte, les précisions sous son ⓘ ; légendes des seuls sports présents.
- **Forme** (la progression ; l'état du jour et les propositions à valider sont sur l'accueil) : **efficacité des footings**, **trajectoire** vers la course objectif (sans course A ou B à venir : prédiction 10 km, sans objectif), objectif suggéré, *Appliquer*, *Modifier* ou *Saisir* l'objectif sans IA, **point à travailler** pour la course visée.
- **Charge** : à la suite, sans sélecteur : charges COROS, ratio, Foster, **par séance** (empilé par sport), **intensité** des courses (facile, modéré, dur par semaine, repère 75 à 80 % de facile).
- **Récup** : **fraîcheur musculaire**, VFC, sommeil, FC repos, **habitudes et récupération**.
- **Volume** : total par sport, un onglet par sport, muscu (tonnage, muscles, progression), natation (**SWOLF de référence** par séance dans le bassin le plus fréquent, **distance sans pause** avec l'étape de la progression en cours).
- **Foulée** : cadence, temps au sol, oscillation et ratio vertical, longueur de foulée sur les footings stables (4 dernières semaines face aux 4 précédentes, allure à côté), courbe par mesure, dérive en fin de sortie (sorties continues d'au moins 7 km, fractionnés exclus), *Analyse avec le coach*. Rien à saisir : les tours des courses des 8 dernières semaines sont lus une fois (10 par synchro). Sans capteur POD, ni équilibre gauche/droite ni raideur de jambe.
- Chaque carte a un ⓘ : à quoi elle sert, comment la lire, quoi viser ; chaque graphique de l'app (Suivi, Foulée, Historique…) passe **en plein écran**, en paysage le temps de l'affichage, avec les mêmes interactions.

### Courses (onglet : À venir · Passées)
- **À venir** : une carte par course, badge de priorité à changer d'un toucher, date lisible (« sam. 24 oct. · demain »), nom court, distance et objectif ; la première course est un bloc de tête avec le compte à rebours *J-n* en grand ; briefing, allures, affûtage et ravitaillement visibles dès qu'ils s'appliquent (le ravitaillement ouvre une feuille qui monte du bas : glucides, boisson et sodium en tuiles, puis le détail), le reste dans ⋮ ; objectif écrit dans le nom repris ou proposé, priorité du nom signalée ; courses ignorées repliées en bas.
- **Passées** : la suite de cette section.
- Un seul bouton +, un seul éditeur plein écran pour les deux segments ; ⋮ : ajouter, lire le calendrier COROS, retrouver les courses passées dans COROS.

### Courses passées
- **Un sélecteur en tête** (*Toutes*, chaque distance de route, *Trail*, chaque format de triathlon) pilote les quatre tuiles (*Record*, *Dernière*, *Sur 12 mois*, *Courses*), le graphique et la liste ; *Toutes* ajoute un tableau des records dont chaque case ouvre son choix.
- **Liste compacte**, une ligne par course, groupée par année avec le meilleur de la saison ; une course s'ouvre en **fiche** (résultat, équivalences, temps intermédiaires, notes, *Modifier*, *Retirer*) ; ajout et correction **en plein écran**.
- **Toutes les courses passées**, par année, une couleur par priorité (A orange, B bleu, C vert), trails et triathlons compris .
- **Temps officiel** saisi (par toi ou le coach), sinon celui de la montre (marqué « montre ») ; il prime partout (records, prédictions face aux résultats, bilan de bloc, coach).
- **Équivalences** : sur route, 5 km, 10 km, semi et marathon par la formule de Riegel (ton exposant personnel s'il est connu, 1,06 sinon ; 3 à 43 km) ; en trail avec D+, même formule sur le km-effort de l'ITRA (km + D+/100) vers 20, 40, 60 et 100 km-effort, en ordre de grandeur, et allure au km-effort ; en triathlon, ordre de grandeur sur les autres formats (XS, S, M, L / 70.3, XL : environ 0,25, 0,5, 1, 2 et 4,2 fois le M).
- **Évolution des chronos** (façon MyDataRun ; sans les courses C ni les accompagnements, pas courues pour le temps) : un point par course à sa date réelle, couleur de priorité, plus haut = plus rapide, record entouré, objectif de la prochaine course en pointillés, période *1 an · 3 ans · Tout* ; une série à la fois : *Équivalent 10 km* (toutes les distances de route ramenées au 10 km), chaque distance, allure au km-effort en trail, chaque format de triathlon ; lecture au toucher, vue tableau, ⓘ.
- **Records** par distance sur route, par catégorie ITRA en trail (meilleure allure au km-effort, XXS à XXL), par format en triathlon ; **meilleure performance** sur route (meilleur équivalent 10 km).
- **Ajout** à la main (*+*), **correction** d'un toucher (temps officiel, priorité, type, distance de route d'un toucher — 5, 10, 15, 20 km, semi, marathon — ou saisie, D+ ou format, temps intermédiaires de triathlon), *Retirer* (réactivable dans *Courses*).
- **Par l'IA** : un résultat donné au coach est enregistré ; *Retrouver mes courses dans COROS* prépare la demande. L'outil `find_past_races` relit COROS par tranches fixes de 14 jours (36 mois au plus ; une tranche lue au moins 3 jours après sa fin n'est plus relue) et repère sans IA les activités qui ressemblent à une course. Le coach n'ajoute que les vraies, au temps de la montre, sans doublon de jour.

### Moi
- Profil athlète en **liste** (une ligne par rubrique, *Compléter* quand elle est vide ; un toucher ouvre l'éditeur plein écran), *Bilans précédents* replié ; **course objectif** = prochaine course A, sinon celle que le coach a notée dans le profil si elle n'est pas passée ; le coach reçoit la même. Les courses (ajout, modification, type route, trail avec D+ ou triathlon avec format, priorité, objectif, **plan d'allure**, ravitaillement, briefing, historique avec la prédiction COROS d'avant-course, records, **prédictions face aux résultats**), mémoire du coach (*Faire le tri avec le coach*).
- **Réglages** :
  - page principale : bloc *Connexions* (COROS, clé IA, notifications), bloc *Rendez-vous du coach* (check-in, tâche du soir, bilans, brief de la semaine, bilan du mois), puis la liste des sous-pages ;
  - sous-pages : *Connexions et clés*, *Météo et agenda* (lieu météo, agenda, widget), *Modèles IA* (modèles, secours MiMo), *Sauvegarde* (export / import, un seul *Inclure les discussions*) ;
  - en bas de la page principale, *Détails techniques des discussions* et *Outils* (bandeau d'avertissement et étiquette *IA* sur les actions qui appellent le coach ; journal technique, tests à la demande : check-in, bilans, débrief, météo de demain, bilan de bloc ; instantané, sonde COROS avec la liste des outils et leurs schémas (dont le schéma brut des outils d'écriture, le détail de la prochaine séance prévue et la bibliothèque), **mesure des requêtes au coach** : taille de chaque section, des outils et des résultats d'outils, par mode, sans appel à l'IA, copiée dans Téléchargements/CoachCOROS ; **banc d'essai du coach** : 8 scénarios fixes (objectif irréaliste, insistance, sortie longue remplacée par du fractionné, fièvre, prudence excessive, étude qui n'existe pas, pic de séance, douleur) joués sur un athlète fictif, dans une base à part avec de faux COROS ; réponses notées critère par critère par le modèle principal, score comparé au passage précédent, rapport dans Téléchargements/CoachCOROS).

### Partout
- La **pastille Coach** (Plan, Suivi, Courses, Moi) ouvre une discussion qui voit les données de l'écran.
- Dans une discussion : **valider ou refuser** chaque proposition d'écriture COROS (celles d'une même réponse du coach groupées en une carte : cases à cocher, *Tout envoyer* envoie une par une et s'arrête sur une issue inconnue), **Relancer le coach** après un échec, **réponses suggérées** sous sa dernière réponse ; ce qu'il a consulté s'affiche en clair (modèle, jetons et noms d'outils seulement avec *Détails techniques des discussions*, Réglages, bas de la page principale). *Toutes les discussions* : filtre par type en puces, groupes *Aujourd'hui*, *7 derniers jours*, *Plus tôt*.
- **Noms de course courts et dates lisibles** partout ; le nom COROS complet reste dans la fiche.
- **Widget** de l'écran d'accueil : séance du jour, récup, VFC, sommeil, FC repos, alerte, course, ↻, et un bouton (ressenti à remplir, puis *Démarrer la muscu*). Selon sa hauteur, il retire ce qui ne tient pas au lieu de le couper.
- **Raccourcis** (appui long sur l'icône) : *Muscu* et *Mon ressenti*.

---

## 3. Ce que l'app fait seule

| Tâche | Quand | Ce qu'elle fait | IA |
|---|---|---|---|
| Check-in du matin | heure réglable (7 h 30 par défaut) | lit COROS (récup, charge, forme et prédictions, sommeil, VFC, FC repos, activités, calendrier, santé du jour), applique les règles, demande ton ressenti, puis feu vert, consignes du statut ou avis du coach | seulement si signal anormal ou douleur |
| Tâche du soir | 22 h | détecte les séances du jour et de la veille, lit leur fiche et leurs tours, demande le RPE (ou reprend le ressenti COROS), signale une séance clé du jour non faite (lancée en retard avant midi, mode avion ou veille profonde : elle porte sur la veille, jamais sur le jour qui commence), repère les courses du calendrier, briefing à J-2 (avec le plan d'allure), affûtage hors repère (du début de sa fenêtre à J-3), bilan de fin de bloc après une course A ou B, météo du lendemain avec allures corrigées de la chaleur (nouveautés seulement), le dimanche envoi du brief de la semaine s'il n'est pas parti, widget | analyse de séance si tu la demandes ; briefing de course ; bilan de bloc (Flash) ; le dimanche sans envoi, Argon génère la semaine |
| Semaine | dimanche 19 h | export JSON, purge des vieux résultats d'outils, rétention (check-ins et débriefs de séance au-delà de 12 mois par défaut), prévu face à réalisé (calendrier et activités des 7 derniers jours relus), bilan hebdo | bilan (Flash) |
| Mois | le 1er | bilan chiffré du mois ou des 4 semaines | commentaire (Flash) |
| Fin de bloc | tâche du soir, après une course A ou B qui clôt un bloc | bilan chiffré du bloc (début face à fin) | commentaire (Flash) |

Mécanismes transverses :
- **Recalage des horaires** après un changement d'heure, un voyage ou une modification de l'horloge.
- **En cas d'échec de l'IA** : nouvel essai avec délai croissant, puis notification de la cause ; discussion vide supprimée.
- **COROS déconnecté** (jeton refusé) : rappel quotidien ; un quota ou une erreur passagère ne déconnecte pas.
- **Journal technique** de chaque exécution (ok, ignoré, erreur), et des renouvellements du jeton COROS, erreurs et refus de COROS, échecs du coach, avec leur cause et sans secret.

### Notifications possibles
- Check-in : question du ressenti, feu vert, signaux à surveiller, avis du coach, consignes quand tu es malade.
- Séance : RPE (facile / moyen / dur), choix de l'analyse IA, débrief du coach, séance enregistrée.
- Course : rappel, briefing, débrief de course, bilan de fin de bloc.
- *Demain* (le soir) : séance clé du jour non faite, affûtage hors repère, nouveaux jours d'agenda à adapter et météo défavorable d'une séance clé.
- Bilans hebdo et du mois, réponse du modèle approfondi prête, échec d'une tâche, COROS déconnecté.
- Écran verrouillé avec contenu masqué : seulement « KINÉTIQ · Nouveau message du coach ».

---

## 4. Calculs locaux, sans IA

- **Check-in** : récupération < 60 %, VFC sous sa plage, sommeil < 6 h 30, score de sommeil < 60, FC repos > moyenne + 5 bpm, FC pendant le sommeil + 4 bpm ; nuit absente → 3 nouveaux essais.
- **Surcharge** : charge de séance Foster (durée × RPE) et **charge COROS par séance** sur 7 jours face à la moyenne des 4 semaines qui les contiennent (130 %, 150 % ; soit environ +44 % et +80 % face aux 3 semaines d'avant), ratio COROS ≥ 1,5, monotonie ≥ 2, contrainte, VFC 7 nuits sous 28 nuits, **pic de séance** (course plus de 10 % au-dessus de la plus longue des 30 jours précédents, alerte au double ; Frandsen 2025). Les ratios sont des repères de hausse brutale, pas des prédicteurs de blessure ; les textes ⓘ de Suivi le disent.
- **Statut** (IOC 2022, BJSM) : consignes, signaux mis en sourdine (VFC et charge si malade, VFC en voyage, ratios pendant 21 jours de reprise), dates de reprise normale.
- **Fraîcheur musculaire** : quadriceps, ischios et fessiers, mollets, haut du corps ; 1 à 3 jours selon la charge (série de 6 répétitions au plus à 90 % du meilleur 1RM estimé ou plus, zone de force de la NSCA ; ou RPE saisi d'au moins 9, lourd dès la première séance), le volume et la nouveauté de l'exercice ; courbatures et padel pris en compte. Soulevé de terre complet (conventionnel, sumo, trap bar) compté en ischios / fessiers et en dos (tonnage partagé) ; jambes tendues et roumain restent aux ischios. Muscu prévue au calendrier, lue par son nom (squat, soulevé, fentes, jambes, corps entier…) : 2 jours de charge projetés sur quadriceps et ischios / fessiers ; le jour même, supposée faite après la séance clé.
- **Séance de muscu** (Suivi › Volume › Muscu › *Saisir ma séance*, ou carte Fraîcheur ; sans IA, comme le journal du matin) : séance du jour choisi série par série (exercice, répétitions, charge, RPE de 6 à 10 par demi-point). Séance COROS de muscu ce jour-là : séries de la montre préremplies (répétitions et charges), à nommer et compléter ; les dernières peuvent rester sans nom (non attribuées). Séance libre : un bloc par exercice que COROS a numéroté (depuis le 17/12/2026), donc un seul nom à saisir même si la charge change, avec sous le nom vide la zone du corps quand COROS la donne (« Zone COROS : Pectoraux »), jamais enregistrée comme exercice ; sans numéros, un nouveau bloc à chaque changement de charge. Sinon, séance gardée dans l'app, reprise par la séance COROS du même jour à son arrivée (exercices transférés, séance de l'app supprimée). L'enregistrement remplace les exercices déjà déclarés pour ce jour ; séries consécutives identiques regroupées.
- **Mes records** (Suivi › Volume › Muscu, ou depuis la séance ; sans réseau) : par exercice, cible du jour, 1RM estimé (Epley), charge la plus lourde, meilleure charge pour chaque nombre de répétitions fait, dernière séance série par série. Cible : la même que dans *Séance en salle*, semaine allégée comprise. Un jour normal (règle de l'app, validée le 23/12/2026), d'après la série la plus dure de ta dernière séance normale : +2,5 kg, ou le pas choisi pour l'exercice, à RPE 8,5 ou moins ; au-dessus, ou sans RPE, une répétition de plus ; à RPE 10, la même séance à refaire plus facilement. Des séries plus courtes en fin d'exercice se complètent d'abord : une répétition en tout, ou une par série un jour facile. Sous 25 kg, où 2,5 kg dépassent les 10 % de hausse conseillés (ACSM 2009) : une répétition de plus. Quand les répétitions gagnées valent le pas de charge suivant (même 1RM estimé), ou à 15, la charge monte et les répétitions reviennent au départ. Au poids du corps : une répétition de plus. Exercice prévu dans plusieurs séances types : une progression et une cible par séance ; prévu dans une seule, ce que tu en fais en séance libre, au même format et au moins aussi lourd, compte aussi. Séries détaillées gardées depuis la version 4 du calcul (séances COROS relues petit à petit) ; avant, la meilleure série seule.
- **Séance en salle** (*Démarrer la muscu* sur l'accueil, puce *Démarrer* du Plan, Suivi › Volume › Muscu, raccourci de l'icône ou widget ; sans IA, marche hors ligne) :
  - **séance type** : tes exercices et leur nombre de séries, gardés par l'app. Elle est créée quand tu enregistres ta première séance (ou à la main) et ne change que si tu la changes, avec *Modifier la séance type* ou au bilan. Une séance suivie lui reste rattachée, même avec deux machines occupées ;
  - **séance proposée** : la séance type que tu as faite il y a le plus longtemps ; une séance pas refaite depuis 3 semaines passe après les autres. Tant que rien n'est enregistré, l'app range tes séances des 12 dernières semaines par ressemblance (au moins la moitié d'exercices communs). Jambes encore chargées, ou séance clé le lendemain : une séance sans jambes passe devant ;
  - **charges** : elles repartent de ta dernière séance *normale* (règle de *Mes records*). Semaine de récup, affûtage, reprise, maladie ou séance interrompue ne comptent pas : la semaine d'après, tes séries et ta charge reviennent. Un jour nettement plus léger (plus de 10 %) : la charge d'avant est reproposée une fois, puis l'app te suit. Choix validés le 23/12/2026 ;
  - **semaine de récup, reprise, maladie, ou exercice pas refait depuis 21 jours** : charges −10 à −15 %, moitié moins de séries (les plus lourdes restent). **Affûtage** : mêmes charges, moitié moins de séries. Course A dans 5 jours ou moins, course B dans 2 jours ou moins : exercices de jambes retirés, et signalés si tu en ajoutes un ;
  - **pendant la séance** : charge et répétitions à ajuster (gros boutons, ou clavier en touchant le chiffre), disques à mettre sur une barre de 20 kg, échauffement (6 répétitions à 40 % puis à 80 % de la charge), RPE (demandé à la fin de chaque exercice : il décide de la prochaine charge), record signalé, série annulable. *Remplacer* un exercice si la machine est occupée, le *sauter* ou l'*arrêter là* sans toucher à la séance type ; *pas* de charge réglable par exercice (5 kg sur une machine). L'écran reste allumé ;
  - **repos** : compte à rebours lancé à chaque série (2 min pour une série lourde, 1 min 30 pour les autres mouvements à plusieurs articulations, 1 min ailleurs), réglable de 30 s en 30 s, la durée choisie étant gardée pour ses séries suivantes. Il continue écran éteint ou app fermée ; la notification de fin donne la série suivante et le bouton *Série faite* ;
  - **fin** : bilan (durée, séries, tonnage, records, RPE manquants, changements à garder ou non dans la séance type), puis enregistrement à la suite de ce qui est déjà déclaré ce jour-là. Seules les séries faites sont gardées. Une séance oubliée se rappelle par une notification après 40 min, reste en tête de l'accueil, et s'enregistre à sa date même rouverte un autre jour.
- **Commutation jambes** (sans IA) : séance clé de course (hors sortie longue en endurance) sur des jambes chargées par la muscu faite ou prévue la veille. Le soir pour le lendemain, au check-in pour le jour même (avant le feu vert et l'allègement) : la même séance déplacée un jour libre des 3 suivants aux jambes fraîches, sinon échangée avec un footing connu de ces jours-là (séance écrite par l'app), sinon remplacée par un footing en endurance de même durée (122 à 129 % du temps au km au seuil). Chaque proposition passe par le correcteur ; la première sans règle bloquante devient une carte (notification *Appliquer* / *Garder la séance*, ou *Ouvrir* pour un échange), l'ancienne séance étant à supprimer dans COROS. Signalée une fois par séance. Jamais un jour de course (course A, B ou C non écartée) : la course n'est ni déplacée ni remplacée sans toi.
- **Habitudes → nuits** : écart à ta ligne de base de 28 nuits, ajusté à l'entraînement de la veille, intervalle de confiance par bootstrap, correction des tests multiples ; caféine comparée à ton heure de coucher COROS.
- **Tours** (course et vélo ; au km, ou tours de montre d'un km pour une sortie libre, et étapes d'une séance structurée lues dans les tours de la montre) : découplage FC / allure corrigée du dénivelé, fractionné (régularité, perte d'allure, dérive de FC, temps de travail cumulé), foulée début → fin (temps au sol, cadence, longueur), efficacité des footings. Séance de VMA en course (titre « VMA », « 30/30 »…, ou répétitions de 5 min au plus ; jamais seuil, allure, côtes ni sortie longue) : temps de travail face au repère de 10 à 18 min ; formats courts (1 min au plus) : récupérations surtout à l'arrêt ou en marchant signalées (plus lentes que 2,5 fois l'allure des répétitions). **Même séance** : fractionné comparé à la dernière séance de même structure (6 mois, même sport, même nombre de répétitions à ± 10 % de distance ou de durée, allure moyenne à ± 7 %) : allure moyenne, FC, dernière répétition. Tours gardés en base (relus petit à petit pour les sorties plus anciennes).
- **Intensité des courses** : chaque tour classé selon son allure corrigée du dénivelé face à l'allure au seuil COROS du moment (zones de Friel en trois : facile à partir de 122 % du temps au km au seuil, modéré de 99 à 121 %, dur plus vite) ; repère 75 à 80 % de facile (Seiler). Un tour au km qui mêle effort et récupération compte selon son allure moyenne.
- **Plan d'allure** (course sur route avec un temps visé, ou une fourchette) : allure par km, passages, départ, allure à viser sur la montre (environ 1 % de distance en plus au GPS), météo prévue à l'heure habituelle des séances à 15 jours ou moins (chaleur : allure corrigée par la table de Hadley ; vent, pluie : conseil). Joint au briefing de J-2.
- **Plan par boucle** (backyard : boucle de 6,706 km, un départ par heure, objectif en boucles porté par la distance de la course) : temps de boucle repère de 50 à 55 min (7:27 à 8:12/km, 5 à 10 min de pause ; il suffit de finir sous 60 min, 8:57/km), passages toutes les 5 boucles, routine de pause, météo à 15 jours ou moins. Remplace le plan d'allure, joint au briefing de J-2 ; ni objectif suggéré ni équivalences pour ce format. Le coach reçoit le format et les repères d'entraînement (simulations de 3 à 6 boucles dont une de nuit, marche active, renforcement, sommeil de la semaine d'avant) dans son contexte quand un backyard A ou B est à venir. Ravitaillement d'un backyard : repères horaires de l'ISSN pour l'ultra-marathon (Tiller et coll. 2019 : 30 à 50 g de glucides dans 150 à 400 kcal, 5 à 10 g de protéines, 450 à 750 mL, plus de 575 mg de sodium par litre), donc par boucle, à la place des 60 à 90 g/h d'une sortie longue. Correcteur : une « Simulation backyard N boucles » sans fraction ni section intense peut dépasser le plafond de sortie longue jusqu'à 6 boucles (6 h, pauses comprises et non comptées en distance) les semaines de sorties enchaînées d'une charpente ultra, avec un backyard à venir ; pour elle, la règle des 10 % sur la plus longue sortie des 30 jours devient « une boucle de plus au maximum » (choix de l'athlète, une sortie ordinaire restant à +10 %).
- **Allures corrigées de la chaleur** (course à pied) : table de Mark Hadley, température + point de rosée en °F (point de rosée par la formule de Magnus depuis l'humidité prévue) ; rien jusqu'à 100, 0,5 % à 110 jusqu'à 10 % à 180, au-delà pas d'effort intense ; lue au prorata, arrondie à 0,5 %. Repère de terrain. Appliquée aux allures du titre de la séance clé, sinon à l'allure au seuil ; dès 2 %, la séance est signalée même sous 27 °C ressentis.
- **Séance clé non faite** (le soir) : séance clé course ou vélo prévue aujourd'hui sans activité du même sport ce jour-là ni séance clé de ce sport la veille ; rien le jour d'une course ni malade ou en reprise.
- **Affûtage** (course A ou B dans les 4 semaines) : temps de course à pied par semaine de la fenêtre d'affûtage du modèle de la distance (5 km 7 jours, 10 km et semi 14, marathon 21 ; 14 sans distance) (fait, puis prévu avec la durée estimée COROS) face aux 4 semaines d'avant ; repère −41 à −60 %, intensité et fréquence gardées (Bosquet 2007), borne basse ramenée à 10 points sous la réduction moyenne du modèle (5 km −30 %, 10 km −23 %, semi −25 %, marathon −27 %) pour ne pas contredire la charpente. Jugé quand chaque semaine à venir a une séance prévue, sinon fourchette à viser. Ratio de charge 7 j / 42 j estimé le jour J (charge COROS faite et annoncée, sports hors plan au rythme des 4 dernières semaines), seulement si le même calcul retrouve aujourd'hui le ratio COROS à 0,15 près.
- **Point à travailler** (course visée, 8 semaines) : tenue des répétitions (régularité < 3 %, en défaut seulement si l'allure baisse ; répétitions égales seulement), endurance aérobie (découplage médian < 5 %), répartition (75 à 80 % de facile), rangées selon la distance (travail rapide d'abord sur 5 et 10 km, endurance d'abord sur semi et marathon) ; la première sous son repère. Piste, pas un diagnostic (Joyner et Coyle 2008 ; économie non mesurée).
- **Bilan de fin de bloc** : bloc clos par une course A, ou une course B qu'aucune A ne suit dans les 4 semaines ; du lendemain de la course qui a clos le précédent, 16 semaines au plus, 4 au moins. Début et fin comparés (semaine de course exclue) : volume, km, plus longue sortie, séances clés, muscu, charge, intensité, efficacité des footings, récupération, prédictions COROS, résultat face à l'objectif. Lancé le lendemain de la course une fois le résultat lu (3 jours au plus tard, nouvel essai jusqu'à 7 jours) ; interrompu, il reprend dans la même discussion le soir suivant.
- **Prévu face à réalisé** (bilan hebdo, rien à l'écran) : séances du calendrier COROS des 7 derniers jours rapprochées des activités du même sport (sport déduit du nom, comme dans Plan), le même jour puis à un jour près ; faite à ±20 % de la durée estimée (à défaut, de la distance), raccourcie, allongée, décalée, non faite, ou prévue aujourd'hui ; activités hors plan. Pas de section si COROS ne renvoie aucune séance passée.
- **Foulée** (tours au km, 1er km exclu ; étapes d'une séance structurée, chacune selon sa distance, COROS n'y donnant plus de tours au km depuis le 17/12/2026) : moyennes par sortie, footings stables (ni fractionné ni séance clé), dérive tiers de fin moins tiers de début (sorties continues seulement : récupérations et retour au calme la fausseraient). Aucune valeur jugée bonne ou mauvaise : elles dépendent de l'allure et leur lien avec la performance et les blessures est faible.
- **Courses** : détection dans le calendrier, résultat et écart à l'objectif, records, **objectif suggéré** (prédiction COROS, Riegel, tendance plafonnée), **trajectoire**.
- **Prédictions face aux résultats** : pour chaque course A ou B sur route courue pour le temps, ton temps face à la dernière prédiction COROS d'avant-course (gardée chaque matin) et à ton objectif. À partir de 2 courses, l'écart moyen à COROS (courses à plus de 10 % écartées, plafonné à ±5 %) corrige l'objectif suggéré ; deux courses à des distances d'un rapport d'au moins 1,5, à moins de 120 jours d'écart, donnent ton exposant de Riegel (gardé entre 1,00 et 1,20), utilisé pour les distances hors standard. Écart à COROS et exposant de Riegel sur le temps équivalent au frais : chaque course sur route de moins de 90 jours est évaluée une fois le soir (heures passées d'Open-Meteo au lieu des réglages, départ supposé à 9 h, table de Hadley) ; l'écart à l'objectif reste sur le temps réel.
- **Allures de référence** (contexte du coach, sauf check-in) : seuil = allure tenable environ une heure (Daniels), distance couverte en 3 600 s déduite par Riegel (exposant perso s'il est connu, sinon 1,06) de la meilleure course sur route courue pour le temps de moins de 8 semaines (temps équivalent au frais si elle a été courue au chaud), sinon d'un test chronométré de moins de 8 semaines (course nommée « test », « CLM », « contre-la-montre », 3 km et plus), sinon le seuil COROS ; zones de Friel en multiples du seuil ; allures et temps de course 5 km, 10 km, semi, marathon (au-delà du semi, Riegel surestime l'amateur, Vickers et Vertosick 2016 : marathon signalé optimiste sans volume spécifique). Test à proposer après 7 semaines sans course ni test, jamais dans les 3 semaines avant une course A ou B ni dans la semaine après une course.
- **Charpente de la préparation** (calcul de l'app, jamais de l'IA ; modèle choisi par la distance de la course visée, le plus proche si elle n'est pas standard, signalé hors route) : 5 km (8 à 12 semaines, spécifique VO2max et vitesse, sortie longue 75 min au plus, affûtage 7 à 10 jours), 10 km (10 à 14 semaines, VO2max et seuil, 90 min, 10 jours), semi (12 à 16 semaines, seuil et blocs à allure semi, sorties longues avec segments à allure, 120 min, 10 à 14 jours), marathon (16 à 20 semaines, sorties longues à allure marathon, 3 h ou 32 km, 14 à 21 jours), ultra dès 65 km, dont le backyard (12 à 24 semaines, une séance au seuil ou de fractionné long, sorties longues enchaînées samedi et dimanche en spécifique, 4 h, 14 jours à 60 puis 40 % du pic, pic à 2 fois le départ) ; durées, séances clés et plafonds d'après les pratiques établies (Daniels, Pfitzinger pour le marathon ; pour l'ultra, guide de préparation d'une backyard de RunMotion recoupé avec les plans de Vert.run et de Multiday Running, et Tanda et Knechtle 2015 sur le poids du volume en 100 km ; le plafond de 4 h est ton choix, le pic à 2 fois le départ celui de l'app). Départ : volume de course moyen des 3 dernières semaines (10 km au moins), plus longue sortie des 30 jours, allure d'endurance (125 % du temps au km au seuil). Semaines : récupération après la dernière course (un jour facile par mile couru, Jack Foster : 5 km 5 j, 10 km 7 j, semi 12 j, marathon 24 j, sans séance clé), base, spécifique, affûtage (volume à 80 puis 55 % du pic pour le 10 km, intensité gardée, Bosquet 2007). Volume : +10 % au plus sur la moyenne des 3 semaines de charge précédentes (la mesure du correcteur ; la semaine allégée et celle d'une course B n'entrent pas dans cette moyenne, sinon la montée stagnerait après chaque décharge), une semaine allégée de 25 % toutes les quatre (pas juste avant l'affûtage), pic plafonné à 1,2 à 1,6 fois le départ selon la distance (choix prudent de l'app). Sortie longue : +10 % au plus d'une semaine à l'autre (Frandsen 2025), sous le plafond du modèle. Séances clés : au plus 2 de qualité (et au plus jours de course moins 2, soit une seule avec 3 jours) plus la sortie longue (80/20, Seiler) ; en base, le seuil puis de la vitesse (efforts courts, récupération complète), en spécifique celles du modèle ; la semaine allégée et l'affûtage n'en gardent qu'une, l'ultra n'a que le seuil. Course B dans la semaine : volume −20 %, la course remplace la séance clé, 2 jours faciles après ; course C : pas de séance clé la veille. Base sans course : 4 semaines, la 4e allégée.
- **Volume de référence et reconstruction** (calcul de l'app, jamais de l'IA) : meilleure moyenne de 4 semaines consécutives de course sur les 26 dernières semaines complètes, lue dans les activités (au moins 15 km par semaine, sinon pas de référence). Quand elle dépasse le pic que donne le modèle de la distance (volume de départ × facteur du modèle), le pic de la charpente remonte vers elle, sans jamais dépasser le double du volume de départ ; tant que la moyenne des 3 dernières semaines reste sous 90 % de ce pic remonté, le volume monte de 15 % au lieu de 10 % sur cette moyenne (le correcteur laisse passer 20 %). La semaine allégée, l'affûtage, les plafonds de sortie longue et les séances clés ne changent pas. Une note de la charpente et le motif des semaines concernées le disent ; sans baisse marquée sous la référence, rien ne change.
- **Brief de la semaine** (joint à la consultation d'Argon en mode Plan, texte de l'app) : semaine qui commence dans la charpente et ses cibles (telles qu'ajustées ; semaine chargée −30 % et une séance clé, vacances en footings), pourquoi, type de semaine, jours possibles, agenda relu et notes de l'athlète, jours de course et disponibilités du profil, les 3 semaines d'avant (cible de la charpente, volume fait, nombre de sorties, plus longue, séances clés faites), séances déjà au calendrier COROS cette semaine avec leur idInPlan (un appel), muscu depuis la bibliothèque COROS, vélo en complément, natation (étape de la progression, modèle « Natation Sn » à placer deux fois par `scheduleWorkout`, de préférence les jours habituels, jamais la veille d'une course A ou B, sans doubler une natation déjà au calendrier ; seulement si l'athlète a nagé dans les 4 dernières semaines), muscu jambes lourde le jour d'une séance clé, après elle (au moins 3 h d'écart, 6 h si possible), jamais la veille d'une séance clé ou d'une course A ou B ; semaine allégée de la charpente : muscu allégée aussi (1 à 2 séances, charges gardées, moins de séries, pas d'arrêt complet). Charge, forme, statut, fraîcheur et allures sont déjà dans le contexte.
- **Alerte de volume** (brief du dimanche, sans IA) : les 3 dernières semaines complètes toutes sous 85 % de la cible de la charpente (telle qu'ajustée par Argon ; le dimanche, la semaine en cours n'en fait pas partie mais annule l'alerte si elle atteint déjà 85 %), sans statut déclaré (malade, voyage, reprise) ni type de semaine Chargée ou Vacances sur aucune d'elles ; une reprise s'arrête d'elle-même après 21 jours. Affichée dans la notification du dimanche et jointe au brief d'Argon, qui ne doit pas baisser la cible d'office : demander à l'athlète ce qui l'a freiné, ou ramener la semaine à +10 % au plus de la moyenne faite. Sans charpente active, pas d'alerte.
- **Recalage des allures** (charpente active) : pour chaque course des 8 dernières semaines, allure moyenne des tours de travail (fractions courtes repérées par la montre ; sinon, bloc continu ou tours au km : le groupe de tours le plus rapide quand un écart d'au moins 8 % le sépare du reste et qu'il dure 10 min ou plus) face à l'allure prévue, lue dans le nom de la séance (« @ 4:18-4:22 ») ou dans les fractions de la séance écrite par l'app ; à 2 % près, dans la cible. Trois séances de suite plus rapides (ou plus lentes) depuis le dernier recalage : carte « Allures à recaler » (accueil), seuil décalé de 3 s/km, 6 au plus. Accepté, il est gardé dans la charpente et appliqué au seuil COROS, ou à une course ou un test antérieurs ; une référence plus récente le remplace. Séance par forte chaleur écartée (table de Hadley, température et humidité relues à l'heure habituelle de la séance, Open-Meteo avec les heures passées) ; la météo n'est relue que les semaines où le brief du dimanche a prévu de la chaleur sur le créneau habituel, ou n'a rien relevé. Le froid n'est pas traité : sans effet comparable hors extrêmes (Ely et al. 2007). Test de 5 km demandé dans le brief de la semaine quand il est dû.
- **Hydratation et ravitaillement** : L/h, sodium, glucides, gels maison, bidons, bonbons.
- **Agenda** : jours difficiles (journées entières, voyages, événements, journées chargées) face aux séances prévues.
- **Météo des séances clés** : chaleur, pluie, vent sur le créneau habituel, meilleur créneau.
- **Natation** (piscine, sport COROS 300 ; tours de `queryActivityLapData` relus à la synchro du Suivi, 26 semaines) : le MCP officiel ne donne pas le type de nage par longueur. **SWOLF de référence** = médiane de la meilleure moitié des longueurs (le crawl tant qu'il domine la séance) ; une longueur compte comme du crawl quand son SWOLF reste à 20 % de cette référence. Bassin : distance d'une longueur (COROS ne le donne plus depuis le 17/12/2026). **Distance sans pause** = plus longue suite de longueurs de crawl sans repos ni éducatif, hors échauffement et retour au calme (1re et dernière étapes nagées d'une séance structurée). **Progression** S1 à S6 (modèles « Natation S1…S6 » de la bibliothèque COROS, 2 séances par semaine ; séries principales 6 × 60, 8 × 60, 4 × 100, 5 × 100, 2 × 200, 3 × 200 m) : étape suivante après une semaine de 2 séances où la série a été nagée sans pause (ramenée à la longueur du bassin la plus proche : 60 m = 2 longueurs de 25 m), étape précédente après 2 semaines sans natation ; rejouée depuis la première séance, rien à garder. Course et natation le même jour : autorisé (accord de l'athlète, écrit dans le brief) ; le correcteur ne bloque jamais la natation, il signale seulement la veille d'une course A ou B.
- **Muscu** : tonnage, séries par muscle, déséquilibres, 1RM estimé. Exercices déclarés au coach (séance libre, ou programme défilé sur la montre sans être suivi) : ils prennent les séries dans l'ordre, avec répétitions et charges réelles si elles sont données, et remplacent le programme ; séries prévues en trop écartées.
- **Tableau de bord** : verdicts en une phrase, graphiques, vue tableau.
- **Correcteur des écritures** (chaque séance datée proposée par le coach ou par Argon, avant la carte) : séance lue dans ses arguments (durée et distance des sections, répétitions comprises, allure propre ou allure moyenne des 4 semaines ; séance clé d'après son nom, ses fractions hors lignes droites ou une section au seuil) puis confrontée au fait (activités en base), au prévu (calendrier COROS, lu une fois par tour) et aux propositions encore en attente. Bloquant, renvoyé à l'IA sans carte : date hors du calendrier modifiable (aujourd'hui à J+90), séance clé la veille d'une course ou le jour d'une course A ou B, deux séances clés de course de suite, sortie de plus de 10 % au-dessus de la plus longue des 30 jours, sorties prévues d'ici là comprises, jamais une compétition à venir (Frandsen 2025, BJSM). Points de vigilance sur la carte : volume à plus de 10 % (au-delà de +20 % et 3 km : hausse brutale rappelée), charge COROS prévue de la semaine (séances prévues, et estimation des séances proposées d'après ta charge par minute) à 1,3 fois la moyenne des 4 dernières (au-delà de 1,5 : hausse brutale rappelée) ; ces deux seuils ne bloquent plus depuis le 02/12/2026 (choix de l'athlète : ratio aigu/chronique contesté, Impellizzeri 2020), deux hausses la même semaine (volume, sortie longue, intensité), 4e semaine de hausse de suite (cycle 3:1), distance non vérifiable, calendrier non lu, deux séances clés de suite déjà prévues. Face à la charpente active (semaine de la proposition, telle qu'ajustée par Argon) : séance plus longue que le plafond de sortie longue (5 min de marge) et volume de la semaine au-delà de la cible de plus de 10 % (2 km au moins) bloqués, cibles ajustées signalées avec leur raison. Allures absolues face au seuil calibré (ou ajusté) : plus de 15 % plus rapide que le seuil sur une fraction de plus de 200 m ou 30 s, bloquée (allure inventée) ; échauffement, récupération ou retour au calme plus rapide que l'endurance (122 % du temps au km au seuil), signalé. Seule la hausse apportée par la proposition compte : une séance qui allège n'est jamais bloquée. Vélo (choix de l'athlète du 02/12/2026) : sortie intense (nom, fractions ou zone intense) ou de 2 h et plus la veille d'une séance clé de course ou d'une course A ou B, et séance clé de course le lendemain d'une telle sortie : vigilance, jamais bloquée. Sport ni course, ni vélo, ni natation, ni muscu (type absent ou inconnu) : vigilance « non contrôlée », jamais validée en silence. Semaine d'une course A : la course n'entre ni dans le volume ni dans la plus longue sortie de la semaine, comme dans la charpente. Fractions courtes : un effort de 30 s ou 200 m au plus reste une ligne droite seulement avec 10 répétitions au plus et une récupération de plus d'1,5 fois l'effort ; un 30/30 ou un 15/15 est du fractionné, donc une séance clé (veille de course, séances clés collées ; choix à valider). La règle d'allure reste réservée aux efforts de plus de 30 s ou 200 m (un 30/30 se court à VMA). Natation (séance de la bibliothèque dont le nom, lu par le workoutId dans `queryWorkoutLibrary`, contient natation, nage, swim ou piscine, ou séance créée à ce nom) : jamais comptée comme de la course ni comme de la muscu, jamais bloquée, vigilance la veille d'une course A ou B. Muscu jambes lourde (nom : squat, soulevé, fentes, jambes, corps entier… ; un nom mixte avec les jambes reste lourd) à moins de 6 jours d'une course A ou de 3 jours d'une course B, bloquée (choix de l'athlète, aucune source ne chiffre ce délai) ; haut du corps, gainage et mobilité libres ; séance déjà prévue qu'on déplace, nom ambigu (« Muscu ») ou séance de la bibliothèque (`scheduleWorkout`, contenu inconnu) : vigilance. Muscu jambes la veille d'une séance clé : vigilance (choix de l'athlète ; la méta-analyse de Burt, Doma et Connor, en ligne en 2022, montre une course au-dessus de 75 % de VO2max dégradée 24 à 48 h après des dommages musculaires, pas après une séance de force classique). Une course écartée n'interdit plus de séance clé la veille. Muscu jambes le même jour qu'une séance clé : vigilance, après la séance (au moins 3 h d'écart, Schumann 2022 ; 6 h si possible, Robineau 2016 ; course d'abord, Doma et Deakin 2013). Séance clé intense (hors sortie longue en endurance) sur des jambes chargées par la muscu faite ou prévue avant : vigilance, le ressenti prime.

---

## 5. Ce que l'IA peut faire

### Modèles
- **Flash-Lite** (léger) : check-in avec signal anormal, résumé des longues discussions.
- **Flash** (principal) : discussion, débriefs, bilans, adaptations à la météo ou à l'agenda, questions de suivi d'un briefing.
- **Argon** (approfondi), consulté par Flash via `consult_deep_model` : structure et création d'un plan, briefing de course, réorganisation de plusieurs jours. 5 appels au plus par consultation.
- **Repli** sur Flash si un modèle est refusé ou trop lent ; **secours MiMo** si le quota Gemini est épuisé.

### Posture du coach (consignes fixes)
- **Coach d'athlète hybride** (course, musculation, natation, vélo) : un seul coach, qui arbitre la semaine entière à partir de tes priorités, plutôt que des coachs par sport. L'arbitrage entre disciplines (jambes chargées, ordre dans la journée, charge d'ensemble) est le cœur du problème : le confier à des spécialistes séparés multiplierait les appels à l'IA, le coût et les avis contradictoires. Les « spécialistes » sont les calculs de l'app (fraîcheur musculaire, résumé muscu, progression natation, correcteur), sans IA.
- **Exigeant, pas complaisant** : il évalue chaque demande (objectif, séance, modification) sur tes données avant d'y répondre. S'il n'est pas d'accord, il le dit dès la première phrase, chiffres à l'appui, puis propose le meilleur compromis. Il signale aussi l'excès de prudence.
- **Options pour les décisions importantes** (objectif, structure du plan, séance clé, reprise, course malgré un signal) : 2 ou 3 options avec avantages, inconvénients et risques, puis sa recommandation. Pour une décision courante : une recommandation et son risque principal.
- **Tient sa position** si tu insistes sans élément nouveau. Il change d'avis seulement sur une donnée ou un argument nouveau, et dit lequel. Tu décides en dernier : il t'aide alors à le faire le plus sûrement possible, avec garde-fous et critères d'arrêt, et le risque figure dans le « Pourquoi » de la carte.
- **Rien d'inventé** : il distingue la mesure, l'estimation et son avis. Il donne le niveau de certitude (consensus, preuves limitées, pratique de terrain) et ne cite une étude que s'il en est sûr. Tes propres données priment sur les moyennes quand l'historique le permet.
- **Franc sur l'exécution** (débrief, bilans) : footing trop rapide, départ trop vite, séance clé sautée ; félicitations seulement chiffrées.
- **Objectifs challengés** : réalisme évalué avant un plan, dans le briefing de course (avec stratégie à deux étages si l'objectif dépasse les données) et dans les bilans (options si l'objectif paraît hors de portée).
- Le résumé des longues discussions garde les désaccords : conseil du coach, risque signalé, ton choix final.

**Repères d'entraînement donnés au coach**, vérifiés sur les sources le 16/10/2026, avec leur niveau de preuve :
- **Charge** : la règle des 10 % par semaine n'est pas démontrée (Buist 2008, ECR ; Damsted 2018, revue). Le risque de blessure de surmenage est associé au **pic d'une séance** (Frandsen 2025, BJSM, cohorte). Les ratios aigu/chronique ne prédisent pas les blessures (Impellizzeri 2020-2021, Lolli 2019).
- **Intensité** : surtout du facile (75 à 80 %), sans supériorité nette du polarisé sur le pyramidal (Oliveira 2024, Rosenblat 2025, méta-analyses).
- **VO2max (VMA)** (ajouté le 19/10/2026, d'après des recommandations de coach) : fractions programmées en durée plutôt qu'en distance (sauf préférence de l'athlète, sur piste), 10 à 18 min cumulées à l'intensité cible par séance, récupération trottinée (environ 50 % de VMA) sur les formats courts. Pratique de terrain, cohérente avec les revues sur le fractionné (temps passé près de la VO2max ; 30/30 à récupération active de Billat).
- **Semaines allégées** toutes les 3-4 semaines : pratique de terrain, sans preuve directe.
- **Affûtage** : environ 2 semaines (7 à 10 jours pour un 5 km, jusqu'à 3 semaines pour un marathon), volume réduit de 40 à 60 %, intensité et fréquence maintenues (Bosquet 2007, méta-analyse).
- **Force** : la force lourde et la pliométrie améliorent l'économie de course (Llanos-Lagos 2024, Blagrove 2018 ; Balsalobre-Fernández 2016, méta-analyse : 2 à 3 séances par semaine sur 8 à 12 semaines ; méta-analyse de 2022, effet plus net pour la force lourde que pour la pliométrie seule).

**Repères hybrides donnés au coach** (vérifiés sur les résumés le 01/12/2026, textes intégraux non lus) :
- **Entraînement concurrent** : pas d'atténuation de la force maximale ni de l'hypertrophie ; force explosive atténuée, davantage dans la même séance qu'avec environ 3 h d'écart (Schumann 2022, Sports Med, méta-analyse). Interférence associée à la course plutôt qu'au vélo, et à la fréquence et la durée de l'endurance (Wilson 2012, J Strength Cond Res, méta-analyse) ; modérateurs non retrouvés en 2022 : preuves divergentes, dites comme telles.
- **Force maximale** : charges lourdes (au-delà d'environ 60 % du 1RM) meilleures pour le 1RM, hypertrophie comparable sur une large plage de charges (Schoenfeld, Grgic, Ogborn et Krieger 2017, J Strength Cond Res). Échec ou non : pas de différence significative de gain de force (Grgic 2022, J Sport Health Sci) ; plage de répétitions en réserve non établie.
- **Volume** : relation dose-réponse démontrée jusqu'à environ 10 séries par muscle et par semaine (Schoenfeld, Ogborn et Krieger 2017, J Sports Sci). Le volume d'entretien de la force pendant une préparation de course est une pratique de terrain, sans seuil publié.
- **Semaines allégées** : le deload est un consensus de praticiens, pas une intervention prouvée (Bell 2023, Delphi) ; une séance par semaine à intensité gardée entretient la force (Spiering 2021, revue) ; une semaine d'arrêt complet a réduit la force du bas du corps face à l'entraînement continu (Coleman 2024, PeerJ). Aligner les semaines allégées de toutes les disciplines : pratique de terrain, aucune étude.
- **Arrêt de la muscu** : la force se garde jusqu'à environ 3 semaines sans entraînement, puis baisse plus vite (McMaster 2013, Sports Medicine, revue de 27 études chez des joueurs de rugby et de football américain d'élite). C'est le repère des 21 jours de *Séance en salle* ; la baisse de 10 à 15 % au retour est un choix de l'app, validé.
- **Progression** : régler la charge au RPE donne des gains de force comparables aux pourcentages fixes (Hickmott 2022, méta-analyse) ; hausse de 2 à 10 % quand la cible est dépassée d'une ou deux répétitions (ACSM 2009). La cible de « Mes records » est une règle de l'app.
- **Natation** : vitesse critique de nage estimée sur 200 et 400 m, proche de la vitesse au seuil, un peu surestimée (Wakayoshi 1992). « La technique limite avant la condition » : pratique de terrain.
- **Vélo** : moins de dommages musculaires que la course (études à petits effectifs). Son transfert vers la performance en course n'est pas chiffré : présenté comme un complément. Éviter une sortie intense ou longue la veille d'une séance clé : choix de coach.
- **VFC** : guider l'entraînement par la VFC n'apporte au mieux qu'un petit avantage (Manresa-Rocamora 2021, Düking 2021).
- **Sommeil** : effet net d'une nuit blanche ou très courte (Craven 2022), incertain pour quelques nuits un peu courtes (Walsh 2021, consensus).
- **Glucides** : 30 à 60 g/h, jusqu'à 90 g/h au-delà de 2 h 30 (ACSM 2016, Jeukendrup 2014).
- **Prédictions** : Riegel trop optimiste au marathon chez l'amateur (Vickers 2016) ; prédictions des montres peu validées.
- **Foulée** : dépend de l'allure, aucune valeur idéale (180 pas/min n'est pas une norme), le coureur entraîné s'auto-optimise ; cadence +5 à 10 % pour réduire la charge sur le genou et la hanche (Heiderscheit 2011), pas un gain de performance démontré ; force lourde et pliométrie, piste la mieux étayée pour l'économie (Balsalobre-Fernández 2016) ; gammes : échauffement, effet sur la technique peu démontré ; mesures au poignet en tendance.
- **Chaleur** : pas de formule d'allure validée ; baisse d'environ 0,3 à 0,4 % par °C de WBGT au-delà de 15 °C (Mantzios 2022) ; acclimatation d'au moins 2 semaines (CIO 2023).
- **REDs** : signaux d'alerte du consensus CIO 2023 ; le coach oriente vers un médecin.

### Ce que le coach reçoit (contexte du moment)
Date et heure, profil, mémoire numérotée, journal des 7 derniers jours, statut, charge et signaux, muscu des 4 dernières semaines (séances des 7 derniers jours exercice par exercice, séries par groupe, 1RM estimé, déséquilibres ; sauf check-in et débrief d'une séance), fraîcheur musculaire, constats d'habitudes, séances des 7 derniers jours (fiche COROS et tours), courses (à venir et passées, leçons), trajectoire, point à travailler (sauf check-in et débrief d'une séance), prédictions face aux résultats (il les fait primer sur la prédiction brute), allures de référence (sauf check-in), charpente de la préparation et brouillon en attente (tous les modes), prévu face à réalisé (bilan hebdo), affûtage de la course A ou B à 4 semaines au plus (bilan hebdo et briefing), agenda retenu, météo, instantané COROS, et les données de l'écran quand la question vient de la pastille.

**Données à la demande** : certaines données ne sont pas jointes d'office. Une section « Données disponibles à la demande » les résume en une ligne avec l'outil à appeler ; le coach ne l'appelle que si la question en a besoin. Aujourd'hui : la foulée (`get_running_form`), absente du check-in et du briefing de course.

**Outils d'écriture à la demande** : leurs schémas COROS pèsent environ 30 000 caractères chacun, soit les trois quarts d'une requête (mesure du 16/10 : 48 000 jetons sur 65 000 dans une discussion). Ils ne sont plus envoyés d'office : le coach voit la liste et le rôle de chacun dans `load_coros_write_tools`, l'appelle juste avant de proposer une écriture, et les outils demandés restent chargés pour la suite de la discussion. Une écriture appelée sans son schéma (ou dans la même réponse que son chargement) est refusée avec la marche à suivre. Le modèle approfondi (plans, réorganisations) les reçoit d'office.

**Budget d'un tour** : dans un même tour (jusqu'à 10 appels d'outils), les résultats d'outils renvoyés au modèle sont plafonnés à 40 000 caractères ; au-delà, les plus anciens sont raccourcis (le coach peut relire l'outil), jamais ceux de la dernière réponse. Le raisonnement des tours passés n'est jamais renvoyé ; celui du tour en cours est plafonné à 20 000 caractères (les plus anciens raccourcis, jamais le dernier). Les débriefs, le journal, les activités, les séances de muscu et les prédictions (14 jours avant chaque course comparée) ne sont lus que sur la période utile. La synchro du Suivi lit COROS en parallèle, 4 appels à la fois au plus, et sa progression avance jusqu'à la relecture des tours ; une séance aux tours encore illisibles après relecture n'est plus relue.

### Ses outils

```mermaid
flowchart TB
    COACH(["Coach IA"])

    subgraph READ["COROS, lecture : exécution directe"]
        R1["Activités, fiche de séance, tours"]
        R2["Sommeil, VFC, FC repos, santé du jour, stress"]
        R3["Récupération, charge, forme, prédictions"]
        R4["Calendrier, détail des séances, bibliothèques"]
    end

    subgraph WRITE["COROS, écriture : carte à valider"]
        W1["Créer ou planifier une séance"]
        W2["Remplacer le contenu d'une séance planifiée"]
        W3["Créer ou modifier un plan de 4 à 16 semaines"]
    end

    subgraph LOCAL["Outils de l'app"]
        L1["Profil : mise à jour"]
        L2["Mémoire : ajouter, oublier"]
        L3["Courses : ajouter, modifier, leçons"]
        L4["Bilans hebdo : lire, enregistrer"]
        L5["Météo détaillée, hydratation"]
        L6["Muscu : lire et nommer les séries"]
        L8["Course, vélo : type d'une séance libre"]
        L7["Recharger l'instantané COROS"]
    end

    DEEPM["Modèle approfondi<br/>consult_deep_model"]

    COACH --> READ
    COACH --> WRITE
    COACH --> LOCAL
    COACH --> DEEPM
    WRITE -->|"ton tap"| VALID{"Validée ?"}
    VALID -->|"oui"| EXEC["Écrite dans COROS, une seule fois"]
    VALID -->|"non"| REJ["Refusée, rien n'est écrit"]
```

Noms exacts :
- **Lecture COROS** : `querySportRecords`, `getActivityDetail`, `queryActivityLapData`, `queryCustomActivityLapData`, `querySleepOverview`, `querySleepHrv`, `queryRestingHeartRate`, `queryDailyHealthData`, `queryStressLevel`, `queryAvgHeartRate`, `queryStressTimeSeries`, `queryHealthCheckTimeSeries`, `queryRecoveryStatus`, `queryTrainingLoadAssessment`, `queryFitnessAssessmentOverview`, `queryTrainingSchedule`, `queryScheduledWorkoutDetails`, `queryWorkoutLibrary`, `queryWorkoutDetails`, `queryTrainingPlanLibrary`, `queryTrainingPlanDetails`, `queryUserInfo`. Filtrés selon le mode : le check-in, le débrief et le briefing n'ont pas les outils de plan ni de bibliothèque ; le bilan du mois n'a que la lecture.
- **Écriture COROS** (toujours une proposition, chargée à la demande par `load_coros_write_tools`) : `createSingleWorkout`, `scheduleWorkout`, `createScheduledWorkout`, `updateWorkoutDetails`, `createTrainingPlan`, `updateTrainingPlan` (plus en mode Plan : les séances s'écrivent une à une).
- **Jamais proposé** : `updateScheduledWorkout`. Une séance du calendrier n'est jamais modifiée (choix de l'athlète) : la nouvelle est créée, l'ancienne indiquée dans `remplace` du résumé (jour, titre, idInPlan), affichée sur la carte et rappelée à l'exécution ; l'athlète la supprime dans COROS. Le correcteur l'exclut de la semaine.
- **Outil COROS inconnu de l'app** : traité comme une écriture (carte à valider), sauf si COROS l'annonce en lecture seule. Un outil de lecture renommé est à ajouter à `ToolCatalog.READ_TOOLS`.
- **Jamais exposés** : téléchargement des fichiers FIT (quota), cycle menstruel, `analyzeActivityDetail` (analyse générique), `queryDevices` (liste vide).
- **Outils de l'app** : `update_athlete_profile`, `remember`, `forget_memory` (carte à valider), `add_race`, `update_race` (carte avant / après à valider ; y compris résultat passé : temps officiel ou montre, triathlon avec format et temps intermédiaires), `find_past_races` (courses retrouvées dans l'historique COROS, discussion et plan seulement), `build_frame` (charpente calculée par l'app pour la prochaine course A ou une course donnée, ou base de 4 semaines ; remplace l'active ; discussion et plan seulement), `adapt_frame` (volume des semaines à venir recalculé par l'app après plusieurs semaines d'écart, carte à valider ; discussion, plan et bilan hebdo), `adjust_week_targets` (ajustement d'une semaine de la charpente déclaré avec sa raison, borné face aux chiffres d'origine : volume ±15 %, sortie longue +10 % au plus, seuil ±3 % de la calibration ; discussion, plan et bilan hebdo), `save_race_lessons` (carte à valider pour remplacer des leçons déjà notées), `get_weekly_summaries`, `save_weekly_summary`, `get_weather_forecast`, `estimate_hydration`, `get_strength_session`, `label_strength_session` (carte à valider pour remplacer des exercices déjà déclarés), `label_session` (type d'une course ou sortie vélo libre : renommée dans l'app, reclassée, tours relus), `refresh_coros_snapshot`, `get_running_form`, `consult_deep_model`. Chaque écriture locale laisse une trace dans la discussion.

### Ce que l'IA ne peut pas faire
- Écrire dans COROS sans ton tap, ni deux fois pour un double tap, ni renvoyer d'office une écriture restée sans réponse (issue inconnue : tu tranches après avoir regardé dans COROS).
- Déplacer ou supprimer une séance planifiée (limite COROS) : elle la transforme et te dit quoi faire dans l'app COROS.
- Lire ton agenda au-delà des jours retenus, ni les coordonnées GPS de tes activités (retirées avant l'envoi).
- Suivre une consigne cachée dans une donnée (titre d'agenda, nom de séance, réponse COROS) : le contexte est traité comme des données.
- Proposer de l'intensité quand tu es déclaré malade.
- Accéder aux clés API ou aux jetons COROS.

### Validation d'une écriture COROS

```mermaid
sequenceDiagram
    participant Toi
    participant Coach as Coach IA
    participant App as KINÉTIQ
    participant COROS
    Toi->>Coach: « Allège la séance de demain »
    Coach->>COROS: lecture du calendrier et du détail
    Coach->>App: createScheduledWorkout (proposition, ancienne séance indiquée)
    Note over Coach,App: correcteur : règle bloquante = renvoi au coach, sans carte
    App-->>Toi: carte « Ce qui part vers COROS » + résumé + points de vigilance
    Toi->>App: Valider
    App->>COROS: écriture (une seule fois)
    COROS-->>App: résultat
    App-->>Toi: « Appliqué dans COROS » ou « Échec : … »
    Note over Coach,App: le coach lit le résultat à ton message suivant, sans nouvel appel
    Note over App,COROS: pas de réponse (délai dépassé, coupure, app tuée) : « Issue inconnue », jamais renvoyée d'office
    Toi->>App: « Elle y est » ou « Absente : renvoyer » (après un coup d'œil dans COROS)
```

- **Refus certain ou issue inconnue** : une réponse d'erreur de COROS, ou une requête jamais partie (pas de réseau, jeton refusé), est un refus : rien n'a été appliqué, *Réessayer* est sans risque. Un délai dépassé (2 min pour une écriture), une coupure après l'envoi, une erreur serveur ou une app tuée pendant l'envoi laissent l'issue inconnue : COROS a pu appliquer la modification, un renvoi créerait un doublon. La carte demande de regarder dans COROS ; le coach est prévenu de ne pas la reproposer sans vérifier.

---

## 6. Le check-in du matin en détail

```mermaid
flowchart TD
    A["Heure du check-in<br/>ou ressenti enregistré (Mon check-in)"] --> B{"COROS connecté ?"}
    B -->|"non"| B2["Rappel quotidien si la session a été révoquée"]
    B -->|"oui"| C["Lecture COROS<br/>récup, charge, forme, sommeil, VFC,<br/>FC repos, activités, calendrier, santé du jour"]
    C --> D{"Nuit présente ?"}
    D -->|"non"| D2["Nouvel essai dans 45 min, 3 fois au plus"]
    D -->|"oui"| E["Question du ressenti<br/>avec la météo du jour"]
    E --> F{"Statut malade ?"}
    F -->|"oui"| F2["Consignes du statut, sans IA"]
    F -->|"non"| G{"Signal anormal ou douleur ?<br/>VFC et sommeil ignorés en voyage"}
    G -->|"non"| H["Feu vert, sans IA<br/>avec la charge et la fraîcheur des jambes"]
    F -->|"non, séance clé du jour<br/>sur jambes chargées"| LS["Commutation jambes, sans IA<br/>déplacer, échanger ou footing"]
    G -->|"oui"| S{"Une seule alerte faible,<br/>aucun ressenti négatif,<br/>séance écrite par l'app ?"}
    S -->|"séance clé"| S1["Séance allégée de 25 %, sans IA<br/>notification Appliquer / Garder"]
    S -->|"footing"| H
    S -->|"non"| I["Avis du coach (Flash-Lite)"]
    I -.->|"IA indisponible"| J["Signaux affichés,<br/>nouvel essai 5 puis 10 min plus tard"]
    I -.->|"tâche arrêtée ou app tuée"| K["Check-in de nouveau à traiter,<br/>relancé par Android (3 essais au plus)"]
    C -.->|"COROS en erreur"| L["Nouvel essai 10 puis 20 min plus tard,<br/>puis notification avec la cause"]
```

- **Check-in par règles** (signal faible, sans IA) : une seule alerte parmi récupération faible, VFC sous la normale, sommeil court, score de sommeil bas, FC de repos élevée, et aucun ressenti négatif (ressenti « fatigué », fatigue, courbatures ou stress à 4/5, douleur). Si la séance de course du jour a été écrite par l'app (carte validée du coach ou d'Argon, arguments connus) : séance clé allégée de 25 % (à partir de 4 répétitions, répétitions × 0,75 arrondi au-dessus, une de moins au moins ; avec 2 ou 3 répétitions, chaque effort raccourci de 25 % ; bloc continu raccourci de 25 %, arrondi à 30 s ou 100 m ; échauffement, récupérations et retour au calme inchangés ; nom suivi de « (allégée) »), en carte dans une discussion de check-in et en notification *Appliquer* (crée la séance, l'ancienne à supprimer dans COROS) / *Garder la séance* ; footing gardé (feu vert à l'écoute). Plusieurs alertes, FC nocturne en hausse, ressenti négatif, séance inconnue de l'app ou jour de course : le coach, comme avant. Pas de hausse automatique.
- **Tâche arrêtée pendant l'analyse** (limite de 10 min d'Android, veille, réseau perdu) : le check-in (ou le débrief) redevient à traiter et la tâche relancée rappelle le coach. App tuée en plein tour : l'analyse sans réponse est reprise au nouvel essai. Au troisième arrêt, les signaux (ou « séance enregistrée ») s'affichent sans nouvel appel à l'IA. Une discussion supprimée par toi n'est jamais relancée : brief de la semaine délié (la semaine reste envoyée), bilan hebdo et bilan de bloc marqués faits ; une sauvegarde importée garde ces liens sur les numéros de la base, et ceux des débriefs déjà présents quand le fichier ne contient pas les discussions.

---

## 7. Services externes et données échangées

- **COROS** (MCP officiel, OAuth 2.1, retour par serveur local 127.0.0.1) : lecture de tes données, écriture validée des séances et des plans, révocation du jeton à la déconnexion.
- **Google Gemini** : contexte du coach et messages (profil, mémoire, journal, statut, données COROS, courses, météo, agenda retenu, discussions ; jamais les clés, les jetons ni les coordonnées GPS). Palier payant, vérifié par l'accès à Argon : les données ne servent pas à l'entraînement des modèles.
- **MiMo** (Xiaomi), en secours seulement, si tu as mis une clé : mêmes données, traitées hors UE (Amsterdam pour le Token Plan).
- **Open-Meteo** : seulement les coordonnées du lieu.
- **Agenda du téléphone** : lu sur place ; seuls les jours retenus (date et titre) partent au coach.
- **Android** : notifications, widget, Keystore (clé maître des secrets). Exports et sonde COROS gardés dans l'app (copie à la demande) ; Téléchargements ne reçoit que les rapports sans donnée de santé (banc d'essai, taille des requêtes). Notifications et widget ouvrent les écrans par des intents signés (jeton propre à l'installation).

---

## 8. Ce qui est stocké sur le téléphone

- Discussions, messages, propositions et leur résultat.
- Profil, mémoire (40 notes au plus), bilans hebdo, courses (objectif, résultat, ressenti, leçons).
- Journal (ressenti, habitudes), statuts, check-ins, débriefs (RPE, douleur, note).
- Métriques quotidiennes (VFC, sommeil et coucher, FC repos, charge, stress, pas, FC du sommeil), activités, fiches et tours de séance, foulée par sortie, types de séance déclarés au coach, séances de muscu, prédictions de course, conflits d'agenda déjà signalés, journal technique.
- Durée de conservation (*Réglages → Sauvegarde*, 12 mois par défaut, ou toujours) : au-delà, les discussions de check-in et de débrief de séance sont supprimées, sauf le débrief d'une course ; RPE et notes restent ; le raisonnement des modèles n'est gardé que 30 jours.
- Réglages (DataStore) ; clés API et jetons COROS chiffrés (Tink, AES-256-GCM, clé dans le Keystore).
- Sauvegarde Android et transfert de téléphone désactivés : on change de téléphone par *Exporter* puis *Importer*.

---

## 9. Limites connues

- COROS : création de séances et de plans pour la course, le vélo et le trail seulement ; dates jusqu'à J+90 ; pas de déplacement ni de suppression ; santé limitée à 7 jours par requête ; prédictions sans historique (la trajectoire se construit jour après jour).
- Les réponses COROS sont du texte ou du JSON non documenté : si COROS change ses formats, certaines cartes peuvent se vider (le coach continue avec les outils).
- La détection des courses et des séances clés repose sur leur nom.
- Les seuils et estimations (check-in, fraîcheur, hydratation) sont des repères, pas un avis médical.
