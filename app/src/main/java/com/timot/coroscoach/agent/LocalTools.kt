package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.MemoryEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.WeeklySummaryEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.llm.Msg
import com.timot.coroscoach.weather.WeatherTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDate
import kotlin.math.roundToInt

/** Outils exécutés dans l'app (profil, mémoire, courses, bilans) ; ceux de [NEEDS_APPROVAL] attendent le tap de l'athlète. */
class LocalTools(
    private val db: CoachDatabase,
    private val weather: WeatherTool? = null,
    /** Exercices des séances de muscu libres (tonnage par muscle). */
    private val strength: StrengthLabeler? = null,
    /** Type des courses et sorties vélo libres (nom COROS par défaut ou trompeur). */
    private val sessions: SessionLabeler? = null,
    /** Courses officielles à retrouver dans l'historique COROS. */
    private val raceFinder: RaceFinder? = null,
    /** Reconstruit l'instantané COROS en ignorant le cache. */
    private val refreshSnapshot: suspend () -> String?,
) {
    private val profileFields = linkedMapOf(
        "goals" to "Objectifs (ex. sub 3h30 au marathon, finir un trail de 50 km)",
        "target_race" to "Course objectif (nom, distance, D+)",
        "target_date" to "Date de la course objectif (YYYY-MM-DD)",
        "level" to "Niveau et historique (années de pratique, records)",
        "weekly_volume" to "Volume actuel (km/sem, heures/sem, nombre de séances)",
        "availability" to "Disponibilités (jours, créneaux, durée max par séance)",
        "injuries" to "Blessures, douleurs, antécédents",
        "preferences" to "Préférences (types de séances, terrain, matériel, home trainer)",
        "zones" to "Zones / repères (FC max, seuil, VMA, allures, FTP)",
        "notes" to "Autres informations durables",
    )

    val names = setOf(
        UPDATE_PROFILE, REMEMBER, FORGET, GET_WEEKLY, SAVE_WEEKLY, REFRESH_SNAPSHOT, ADD_RACE, UPDATE_RACE,
        WEATHER, HYDRATION, SAVE_RACE_LESSONS, GET_STRENGTH, LABEL_STRENGTH, LABEL_SESSION, GET_RUNNING_FORM, FIND_RACES,
        BUILD_FRAME, ADJUST_WEEK, ADAPT_FRAME,
    )

    private fun raceProperties(requireAll: Boolean) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            if (!requireAll) {
                putJsonObject("id") {
                    put("type", "integer")
                    put("description", "Identifiant de la course (#id)")
                }
            }
            putJsonObject("name") { put("type", "string"); put("description", "Nom officiel de la course seul : jamais la priorité, l'objectif ni la date, qui ont leurs champs") }
            putJsonObject("date") { put("type", "string"); put("description", "Date (YYYY-MM-DD)") }
            putJsonObject("distance_km") { put("type", "number"); put("description", "Distance en km") }
            putJsonObject("goal") { put("type", "string"); put("description", "Objectif : temps visé au format h:mm:ss ou mm:ss (ex. 1:31:30, 40:00), éventuellement suivi d'un texte ; ou « finir », « accompagnement »…") }
            putJsonObject("priority") {
                put("type", "string")
                put("description", "A = objectif principal, B = préparation, C = sortie / accompagnement (pas de briefing)")
                putJsonArray("enum") { add(JsonPrimitive("A")); add(JsonPrimitive("B")); add(JsonPrimitive("C")) }
            }
            putJsonObject("notes") { put("type", "string"); put("description", "Parcours, dénivelé, heure de départ, logistique…") }
            putJsonObject("sport") {
                put("type", "string")
                put("description", "run = course sur route (défaut), trail, triathlon, backyard = ultra en boucles (distance_km = boucles visées × 6,706)")
                putJsonArray("enum") { RACE_SPORTS.forEach { add(JsonPrimitive(it)) } }
            }
            putJsonObject("official_time") { put("type", "string"); put("description", "Course passée : temps officiel (classement), h:mm:ss ou mm:ss" + if (requireAll) "" else " ; chaîne vide pour l'effacer") }
            putJsonObject("elevation_gain_m") { put("type", "integer"); put("description", "Trail : dénivelé positif en mètres (km-effort = km + D+/100)") }
            putJsonObject("watch_time") { put("type", "string"); put("description", "Course passée : temps de la montre (activité COROS), si le temps officiel n'est pas connu") }
            putJsonObject("tri_format") {
                put("type", "string")
                put("description", "Triathlon : xs, s (sprint), m (olympique), l (70.3 ou L), xl (Ironman)")
                putJsonArray("enum") { RaceHistory.TriFormat.entries.forEach { add(JsonPrimitive(it.key)) } }
            }
            TRI_SPLITS.forEach { (key, label) -> putJsonObject(key) { put("type", "string"); put("description", "Triathlon : temps $label, h:mm:ss ou mm:ss (facultatif)") } }
            if (!requireAll) {
                putJsonObject("ignored") { put("type", "boolean"); put("description", "true pour retirer la course du suivi") }
            }
        }
        putJsonArray("required") {
            if (requireAll) {
                add(JsonPrimitive("name"))
                add(JsonPrimitive("date"))
            } else {
                add(JsonPrimitive("id"))
            }
        }
    }

    /** Définitions envoyées au LLM pour [mode] (voir [ToolScope.allowsLocal]). */
    fun definitions(mode: AgentMode): List<JsonObject> = definitions().filter { def ->
        val name = (def["function"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
        name == null || ToolScope.allowsLocal(mode, name)
    }

    fun definitions(): List<JsonObject> = listOf(
        Msg.functionTool(
            UPDATE_PROFILE,
            "Propose une mise à jour du profil athlète : rien n'est écrit avant que l'athlète valide la carte (avant / après). " +
                "Seuls les champs fournis sont remplacés ; fournis la valeur complète du champ, et regroupe les champs dans un seul appel.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    profileFields.forEach { (field, description) ->
                        putJsonObject(field) {
                            put("type", "string")
                            put("description", description)
                        }
                    }
                }
            },
        ),
        Msg.functionTool(
            REMEMBER,
            "Mémorise un fait DURABLE, utile pendant des mois et absent du profil : préférence ou contrainte stable, réaction " +
                "récurrente à l'entraînement, antécédent de blessure, évènement de vie qui pèse sur l'entraînement. Jamais l'état " +
                "du jour (fatigue, sommeil, séance, météo), une donnée COROS ni un doublon. ${MemoryBook.MAX} notes au plus.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("note") {
                        put("type", "string")
                        put("description", "Fait durable, en une phrase autonome, datée si utile")
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("note")) }
            },
        ),
        Msg.functionTool(
            FORGET,
            "Propose de supprimer une note de mémoire fausse, obsolète, en double ou sans intérêt sur le long terme : carte à valider, " +
                "rien n'est supprimé avant le tap de l'athlète. Les numéros se resserrent ensuite.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("numero") {
                        put("type", "integer")
                        put("description", "Numéro de la note tel qu'affiché (#n)")
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("numero")) }
            },
        ),
        Msg.functionTool(
            GET_RUNNING_FORM,
            "Foulée de course calculée par l'app d'après les tours COROS : cadence, temps au sol, oscillation et ratio vertical, " +
                "longueur de foulée, moyennes des footings sur 4 semaines face aux 4 précédentes, dérive en fin de sortie, détail par sortie.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("weeks") {
                        put("type", "integer")
                        put("description", "Semaines couvertes par le détail des sorties (4 à 8, défaut 8)")
                    }
                }
            },
        ),
        Msg.functionTool(
            GET_WEEKLY,
            "Renvoie les derniers bilans hebdomadaires enregistrés.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("limit") {
                        put("type", "integer")
                        put("description", "Nombre de bilans (défaut 4)")
                    }
                }
            },
        ),
        Msg.functionTool(
            SAVE_WEEKLY,
            "Enregistre le bilan d'une semaine (utilisé lors du bilan hebdo).",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("week_start") {
                        put("type", "string")
                        put("description", "Lundi de la semaine concernée (YYYY-MM-DD)")
                    }
                    putJsonObject("summary") {
                        put("type", "string")
                        put("description", "Bilan concis : volume, intensité, charge, sommeil/récup, ressenti, points d'attention")
                    }
                }
                putJsonArray("required") {
                    add(JsonPrimitive("week_start"))
                    add(JsonPrimitive("summary"))
                }
            },
        ),
        Msg.functionTool(
            ADD_RACE,
            "Ajoute une course : à venir (briefing J-2 automatique, débrief après la course), ou passée avec son résultat " +
                "(Courses › Passées : temps officiel, sinon temps montre ; triathlon avec son format et ses temps intermédiaires).",
            raceProperties(requireAll = true),
        ),
        Msg.functionTool(
            UPDATE_RACE,
            "Propose de modifier une course existante (seuls les champs fournis changent), dont son temps officiel, ou de la retirer " +
                "du suivi : carte avant / après, rien ne change avant le tap de l'athlète. Regroupe les champs dans un seul appel.",
            raceProperties(requireAll = false),
        ),
        Msg.functionTool(
            SAVE_RACE_LESSONS,
            "Enregistre les leçons d'une course (3 maximum, concrètes : gestion d'allure, nutrition, échauffement…). Leçons déjà " +
                "notées : le remplacement passe par une carte à valider. " +
                "Elles seront rappelées dans les briefings des prochaines courses.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("race_id") { put("type", "integer"); put("description", "Identifiant de la course (#id)") }
                    putJsonObject("lessons") { put("type", "string"); put("description", "Leçons, une par ligne") }
                }
                putJsonArray("required") { add(JsonPrimitive("race_id")); add(JsonPrimitive("lessons")) }
            },
        ),
        Msg.functionTool(
            WEATHER,
            "Prévisions météo Open-Meteo (jusqu'à 16 j) pour le lieu de l'athlète ou un autre lieu (course à l'extérieur). " +
                "Fournis date (+ heures) pour le détail heure par heure d'un créneau de séance.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("days") { put("type", "integer"); put("description", "Nombre de jours (1-16, défaut 7)") }
                    putJsonObject("date") { put("type", "string"); put("description", "Jour à détailler heure par heure (YYYY-MM-DD)") }
                    putJsonObject("from_hour") { put("type", "integer"); put("description", "Début du créneau (0-23, défaut 6)") }
                    putJsonObject("to_hour") { put("type", "integer"); put("description", "Fin du créneau (0-23, défaut 21)") }
                    putJsonObject("location") { put("type", "string"); put("description", "Ville si différente du lieu habituel") }
                }
            },
        ),
        Msg.functionTool(
            HYDRATION,
            "Calcule l'hydratation (L/h, bidons, sodium) et le plan de ravitaillement (glucides/h, gels maison malto + fructose, " +
                "bidons énergie au vélo, bonbons, timing) d'une sortie selon sport, durée, chaleur, humidité, intensité et poids. " +
                "À utiliser pour toute sortie vélo ≥ 100 km ou ≥ 3 h, les sorties longues, les courses de plus de 75 min et les longues sorties par temps chaud.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("duration_hours") { put("type", "number"); put("description", "Durée prévue en heures") }
                    putJsonObject("temperature_c") { put("type", "number"); put("description", "Température moyenne prévue pendant la sortie (°C)") }
                    putJsonObject("humidity_pct") { put("type", "integer"); put("description", "Humidité relative moyenne (%)") }
                    putJsonObject("intensity") {
                        put("type", "string")
                        put("description", "Intensité globale")
                        putJsonArray("enum") { add(JsonPrimitive("facile")); add(JsonPrimitive("modérée")); add(JsonPrimitive("soutenue")) }
                    }
                    putJsonObject("body_weight_kg") { put("type", "number"); put("description", "Poids de l'athlète (kg) si connu") }
                    putJsonObject("bottle_ml") { put("type", "integer"); put("description", "Contenance d'un bidon (défaut 750)") }
                    putJsonObject("sport") {
                        put("type", "string")
                        put("description", "Sport (défaut course)")
                        putJsonArray("enum") { add(JsonPrimitive("course")); add(JsonPrimitive("vélo")) }
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("duration_hours")); add(JsonPrimitive("temperature_c")) }
            },
        ),
        Msg.functionTool(
            GET_STRENGTH,
            "Séries d'une séance de muscu enregistrées par la montre (répétitions, charge, durée) et exercices déjà déclarés. " +
                "À appeler avant label_strength_session, pour vérifier que le nombre de séries déclaré correspond.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("date") { put("type", "string"); put("description", "Date de la séance (YYYY-MM-DD)") }
                    putJsonObject("label_id") { put("type", "string"); put("description", "Identifiant COROS, si plusieurs séances ce jour-là") }
                }
                putJsonArray("required") { add(JsonPrimitive("date")) }
            },
        ),
        Msg.functionTool(
            LABEL_STRENGTH,
            "Déclare les exercices d'une séance de muscu pour le tonnage par muscle, la progression et la fraîcheur musculaire : séance libre " +
                "(COROS ne nomme pas les exercices) ou programme défilé sur la montre sans être suivi (les exercices déclarés remplacent ceux du " +
                "programme ; les séries prévues en trop sont écartées). Exercices dans l'ordre de la séance, chacun avec son nombre de séries " +
                "consécutives : le 1er prend les premières séries enregistrées, etc. ; pour un programme, déclare aussi les exercices du programme " +
                "réellement faits, à leur place. Répétitions et charge : celles de la montre, sauf reps et weight_kg donnés (à donner pour chaque " +
                "exercice qui en remplace un du programme : la montre n'a enregistré que les valeurs prévues ; une série en plus de la montre " +
                "demande reps). Biset ou superset enregistré en une seule série : un seul exercice avec les deux groupes musculaires " +
                "(tonnage partagé). Séance déjà déclarée : le remplacement passe par une carte à valider. Récapitule ensuite le résultat à l'athlète.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("date") { put("type", "string"); put("description", "Date de la séance (YYYY-MM-DD)") }
                    putJsonObject("label_id") { put("type", "string"); put("description", "Identifiant COROS, si plusieurs séances ce jour-là") }
                    putJsonObject("exercises") {
                        put("type", "array")
                        put("description", "Exercices dans l'ordre de la séance")
                        putJsonObject("items") {
                            put("type", "object")
                            putJsonObject("properties") {
                                putJsonObject("name") { put("type", "string"); put("description", "Nom de l'exercice, ex. Développé couché") }
                                putJsonObject("sets") { put("type", "integer"); put("description", "Nombre de séries consécutives") }
                                putJsonObject("reps") { put("type", "integer"); put("description", "Répétitions réelles par série (sinon celles de la montre)") }
                                putJsonObject("weight_kg") {
                                    put("type", "number")
                                    put(
                                        "description",
                                        "Charge réelle par série en kg, 0 = poids du corps (sinon celle de la montre) ; par haltère ou par côté si l'athlète " +
                                            "la note ainsi, toujours de la même façon pour un même exercice",
                                    )
                                }
                                putJsonObject("muscles") {
                                    put("type", "array")
                                    put("description", "Groupe(s) musculaire(s) principal(aux) ; deux pour un biset")
                                    putJsonObject("items") {
                                        put("type", "string")
                                        putJsonArray("enum") { MuscleGroup.entries.forEach { add(JsonPrimitive(it.key)) } }
                                    }
                                }
                            }
                            putJsonArray("required") { add(JsonPrimitive("name")); add(JsonPrimitive("sets")); add(JsonPrimitive("muscles")) }
                        }
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("date")); add(JsonPrimitive("exercises")) }
            },
        ),
        Msg.functionTool(
            LABEL_SESSION,
            "Déclare le type d'une course ou d'une sortie vélo déjà faite quand son nom ne le dit pas : séance libre (COROS la nomme " +
                "d'après le lieu, « Lyon Course ») ou nom trompeur. L'app la renomme chez elle (« Fractionné 10 x 400 m · Lyon Course », " +
                "jamais dans COROS), la reclasse (séance clé, repère de VMA, courbes de foulée) et relit ses tours (2 appels COROS). Les " +
                "répétitions ne comptent que si la montre les a enregistrées en tours : le résultat dit si elles ont été repérées. " +
                "kind = ${SessionLabels.NONE} retire l'étiquette. N'étiquette que ce que l'athlète a dit avoir fait.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("date") { put("type", "string"); put("description", "Date de la séance (YYYY-MM-DD)") }
                    putJsonObject("label_id") { put("type", "string"); put("description", "Identifiant COROS, si plusieurs séances ce jour-là") }
                    putJsonObject("kind") {
                        put("type", "string")
                        put("description", SessionLabels.Kind.entries.joinToString("; ") { "${it.key} = ${it.description}" } + "; ${SessionLabels.NONE} = retirer l'étiquette")
                        putJsonArray("enum") {
                            SessionLabels.Kind.entries.forEach { add(JsonPrimitive(it.key)) }
                            add(JsonPrimitive(SessionLabels.NONE))
                        }
                    }
                    putJsonObject("structure") {
                        put("type", "string")
                        put("description", "Structure courte, surtout pour un fractionné : « 10 x 400 m r 200 m », « 3 x 10' seuil » (facultatif)")
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("date")); add(JsonPrimitive("kind")) }
            },
        ),
        Msg.functionTool(
            FIND_RACES,
            "Repère dans l'historique COROS, depuis une date (36 mois au plus), les activités qui ressemblent à des courses " +
                "officielles absentes des courses de l'app (nom de course, triathlon, distance de course courue vite). Lecture " +
                "seule, sans IA : ajoute ensuite celles qui en sont avec add_race. Peut prendre une minute la première fois.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("since") { put("type", "string"); put("description", "Début de la recherche (YYYY-MM-DD) ; 12 mois par défaut") }
                }
            },
        ),
        Msg.functionTool(
            BUILD_FRAME,
            "Calcule la charpente de la préparation (calcul de l'app, jamais le tien) et la propose à l'athlète, selon le modèle de la " +
                "distance (5 km, 10 km, semi, marathon) et ce qui a été fait : phases, volume de course par semaine, plafond de " +
                "sortie longue, séances clés, semaines allégées, affûtage, courses B et C. Par défaut pour la prochaine course A ; " +
                "elle ne remplace la charpente active qu'après validation de la carte. Renvoie toutes les semaines (aperçu), à présenter à l'athlète.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("run_days") { put("type", "integer"); put("description", "Jours de course à pied par semaine (2 à 7)") }
                    putJsonObject("race_id") { put("type", "integer"); put("description", "Course visée (#id) ; par défaut la prochaine course A") }
                    putJsonObject("base") { put("type", "boolean"); put("description", "true : base de 4 semaines sans course visée") }
                }
                putJsonArray("required") { add(JsonPrimitive("run_days")) }
            },
        ),
        Msg.functionTool(
            ADJUST_WEEK,
            "Ajuste les chiffres d'une semaine de la charpente quand la semaine d'avant le justifie (séances faites ou manquées, " +
                "allures tenues ou non, forme). À appeler AVANT de proposer des séances qui s'en écartent. Bornes vérifiées par " +
                "l'app, face aux chiffres d'origine : volume ±15 %, sortie longue +10 % au plus, seuil ±3 % de la calibration. " +
                "Renvoie les nouvelles cibles, que les séances doivent respecter (le correcteur les applique).",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("week_start") { put("type", "string"); put("description", "Lundi de la semaine (YYYY-MM-DD) ; par défaut la semaine qui commence") }
                    putJsonObject("volume_km") { put("type", "number"); put("description", "Nouveau volume de course de la semaine (km)") }
                    putJsonObject("long_run_min") { put("type", "integer"); put("description", "Nouveau plafond de sortie longue (min)") }
                    putJsonObject("threshold_pace") { put("type", "string"); put("description", "Nouvelle allure au seuil (m:ss par km)") }
                    putJsonObject("reason") { put("type", "string"); put("description", "Ce qui, dans la semaine d'avant, justifie l'ajustement (chiffres à l'appui)") }
                }
                putJsonArray("required") { add(JsonPrimitive("reason")) }
            },
        ),
        Msg.functionTool(
            ADAPT_FRAME,
            "Recalcule le volume de toutes les semaines à venir de la charpente quand le réalisé s'en écarte plusieurs semaines de " +
                "suite (au moins ${FrameAdapt.WEEKS_ABOVE} au-dessus, ou ${UnderLoad.WEEKS} en dessous). Calcul de l'app, jamais le tien : +10 % au plus par " +
                "semaine, pic relevé de 20 % au plus ; phases, séances clés, sortie longue et course visée ne changent pas. Crée une " +
                "carte avant / après : rien ne change sans validation de l'athlète. Pour une seule semaine : $ADJUST_WEEK.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {}
            },
        ),
        Msg.functionTool(
            REFRESH_SNAPSHOT,
            "Recharge l'instantané des données COROS (sommeil, VFC, activités, calendrier) en ignorant le cache.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {}
            },
        ),
    )

    /**
     * Ligne affichée dans la discussion après une écriture locale (profil, mémoire, courses), pour que rien ne
     * s'installe sans que l'athlète le voie. Null pour une lecture ou un échec.
     */
    fun audit(name: String, args: JsonObject, result: String): String? = when (name) {
        REMEMBER -> if (result.startsWith("Mémorisé")) "Mémorisé : ${args["note"]?.jsonPrimitive?.contentOrNull.orEmpty()}" else null
        FORGET -> if (result.contains("supprimée")) result.substringBefore(". ") else null
        UPDATE_PROFILE -> args.keys.takeIf { it.isNotEmpty() }?.let { keys ->
            "Profil mis à jour : " + keys.joinToString(", ") { k -> profileFields[k]?.substringBefore(" (") ?: k }
        }
        ADD_RACE, UPDATE_RACE -> if (result.startsWith("Erreur") || result.contains("introuvable")) null else result.take(160)
        LABEL_SESSION -> if (result.startsWith("Séance du") || result.startsWith("Étiquette retirée")) result.substringBefore("».") + "»" else null
        ADJUST_WEEK -> if (result.startsWith("Cibles ajustées")) result.substringBefore(". Les séances").trimEnd('.') + "." else null
        BUILD_FRAME -> if (result.startsWith("Charpente enregistrée")) result.lineSequence().first().replace(" (onglet Plan)", "") else null
        SAVE_WEEKLY -> if (result.startsWith("Bilan enregistré")) "Bilan enregistré : semaine du ${args["week_start"]?.jsonPrimitive?.contentOrNull.orEmpty().take(10)}." else null
        SAVE_RACE_LESSONS -> result.takeIf { it.startsWith("Leçons enregistrées") }
        LABEL_STRENGTH -> if (strengthSaved(result)) "Muscu : " + result.lineSequence().first() else null
        else -> null
    }

    /** Aperçu d'un outil à valider ([NEEDS_APPROVAL]) : ce que la carte montre à l'athlète, sans rien écrire. */
    sealed interface Preview {
        /** Rien à proposer (erreur, ou rien à changer) : [text] est renvoyé tel quel au modèle. */
        data class None(val text: String) : Preview

        /** [before] et [after] sont calculés par l'app, pas rédigés par le modèle ; [detail] complète sa réponse. */
        data class Card(val title: String, val before: String, val after: String, val detail: String = "") : Preview
    }

    /**
     * Arguments à garder sur la carte : le numéro affiché d'une note (#n) change après une suppression, la carte désigne
     * donc la note par son identifiant. [frozenMemories] : mémoire telle qu'affichée au début du tour.
     */
    suspend fun pin(name: String, args: JsonObject, frozenMemories: List<MemoryEntity>? = null): JsonObject {
        // Séance désignée par son identifiant : une autre séance du même jour ne prendra pas sa place.
        if (name == LABEL_STRENGTH) return strengthReplacement(args)?.let { JsonObject(args + ("label_id" to JsonPrimitive(it.labelId))) } ?: args
        if (name != FORGET) return args
        val number = (args["numero"] ?: args["id"])?.jsonPrimitive?.intOrNull
        val target = number?.let { MemoryBook.byNumber(frozenMemories ?: db.memories().all(), it) }
        return buildJsonObject {
            put("numero", number)
            target?.let { put(NOTE_ID, it.id) }
        }
    }

    /** Vrai si cet appel doit attendre le tap : outil de [NEEDS_APPROVAL], sauf première saisie (leçons d'une course, exercices d'une séance), où rien n'est perdu. */
    suspend fun needsApproval(name: String, args: JsonObject): Boolean {
        if (name !in NEEDS_APPROVAL || name !in names) return false
        if (name == LABEL_STRENGTH) return strengthReplacement(args) != null
        if (name != SAVE_RACE_LESSONS) return true
        val race = args["race_id"]?.jsonPrimitive?.longOrNull?.let { db.races().get(it) }
        return !race?.lessons.isNullOrBlank() && lessons(args).isNotEmpty()
    }

    private fun date(args: JsonObject): LocalDate? =
        args["date"]?.jsonPrimitive?.contentOrNull?.trim()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun labelId(args: JsonObject): String? = args["label_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /** Exercices fournis à label_strength_session. */
    private fun strengthLabels(args: JsonObject): List<StrengthLabel> =
        (args["exercises"] as? JsonArray).orEmpty().mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            StrengthLabel(
                exercise = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                sets = o["sets"]?.jsonPrimitive?.intOrNull ?: o["sets"]?.jsonPrimitive?.doubleOrNull?.toInt() ?: 0,
                muscles = (o["muscles"] as? JsonArray).orEmpty().mapNotNull { m -> (m as? JsonPrimitive)?.contentOrNull?.let { MuscleGroup.fromKey(it) } },
                reps = o["reps"]?.jsonPrimitive?.intOrNull ?: o["reps"]?.jsonPrimitive?.doubleOrNull?.toInt(),
                weightKg = o["weight_kg"]?.jsonPrimitive?.doubleOrNull,
            )
        }

    /** Exercices déjà déclarés que label_strength_session remplacerait ; null pour une première déclaration. */
    private suspend fun strengthReplacement(args: JsonObject): StrengthLabeler.Replacement? {
        val day = date(args) ?: return null
        return strength?.replacement(day, labelId(args), strengthLabels(args))
    }

    /** Leçons fournies à save_race_lessons : trois lignes au plus. */
    private fun lessons(args: JsonObject): String =
        args["lessons"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().lines().filter { it.isNotBlank() }.take(3).joinToString("\n")

    /** Course [race] modifiée par update_race, et avertissement sur les temps illisibles. */
    private suspend fun updatedRace(race: RaceEntity, args: JsonObject): Pair<RaceEntity, String> {
        fun text(key: String, old: String) = args[key]?.jsonPrimitive?.contentOrNull ?: old
        val date = text("date", race.date).takeIf { runCatchingCancellable { LocalDate.parse(it) }.isSuccess } ?: race.date
        return withResult(
            race.copy(
                name = text("name", race.name),
                date = date,
                distanceKm = args["distance_km"]?.jsonPrimitive?.doubleOrNull ?: race.distanceKm,
                goal = text("goal", race.goal),
                priority = text("priority", race.priority).uppercase().takeIf { it in setOf("A", "B", "C") } ?: race.priority,
                notes = text("notes", race.notes),
                dismissed = args["ignored"]?.jsonPrimitive?.booleanOrNull ?: race.dismissed,
            ),
            args,
        )
    }

    /** Valeur d'un champ sur une carte : une seule ligne, pour ne pas imiter le champ suivant. */
    private fun cardValue(text: String) = ActionSummary.oneLine(text).ifBlank { "(vide)" }

    /** Leçons sur une carte : une par ligne, précédées d'un tiret. */
    private fun lessonLines(text: String) = text.lines().filter { it.isNotBlank() }.joinToString("\n") { "- " + ActionSummary.oneLine(it) }.ifEmpty { "(vide)" }

    /** Champs d'une course modifiables par update_race, en clair pour la carte. */
    private fun raceFields(r: RaceEntity): List<Pair<String, String>> {
        fun time(seconds: Int?) = seconds?.let(RaceResults::format).orEmpty()
        return listOf(
            "Nom" to r.name,
            "Date" to r.date,
            "Distance" to r.distanceKm?.let { "$it km" }.orEmpty(),
            "Objectif" to r.goal,
            "Priorité" to r.priority,
            "Notes" to r.notes,
            "Suivi" to if (r.dismissed) "retirée du suivi" else "suivie",
            "Sport" to r.sport,
            "Format de triathlon" to r.triFormat.orEmpty(),
            "Dénivelé positif" to r.elevationGainM?.let { "$it m" }.orEmpty(),
            "Temps officiel" to time(r.officialSeconds),
            "Temps montre" to time(r.resultSeconds),
            "Natation" to time(r.swimSeconds),
            "Transition T1" to time(r.t1Seconds),
            "Vélo" to time(r.bikeSeconds),
            "Transition T2" to time(r.t2Seconds),
            "Course à pied" to time(r.runSeconds),
        )
    }

    /** Ce que [execute] ferait pour [name], sans l'écrire : avant / après pour la carte à valider. Arguments passés par [pin]. */
    suspend fun preview(name: String, args: JsonObject): Preview = when (name) {
        UPDATE_PROFILE -> {
            val current = db.profile().get() ?: AthleteProfileEntity()
            // Mêmes valeurs que l'écriture (champ plafonné) ; un champ inchangé n'apparaît pas sur la carte.
            val changes = profileFields.keys.mapNotNull { key ->
                val new = (args[key] as? JsonPrimitive)?.contentOrNull?.take(PROFILE_FIELD_MAX) ?: return@mapNotNull null
                val old = profileValue(current, key)
                if (new == old) null else Triple(profileFields.getValue(key).substringBefore(" ("), old, new)
            }
            // Même refus qu'à l'écriture, mais avant la carte : un champ en liste ou en objet n'est pas appliqué au tap.
            val malformed = profileFields.keys.firstOrNull { args[it] != null && args[it] !is JsonPrimitive }
            if (malformed != null) {
                Preview.None("Erreur : le champ $malformed doit être un texte.")
            } else if (changes.isEmpty()) {
                Preview.None("Profil déjà à jour : aucune modification à valider.")
            } else {
                Preview.Card(
                    title = "Profil : " + changes.joinToString(", ") { it.first },
                    before = changes.joinToString("\n") { "${it.first} : ${cardValue(it.second)}" },
                    after = changes.joinToString("\n") { "${it.first} : ${cardValue(it.third)}" },
                )
            }
        }
        FORGET -> {
            val id = args[NOTE_ID]?.jsonPrimitive?.longOrNull
            val target = id?.let { db.memories().all().firstOrNull { m -> m.id == it } }
            when {
                target != null -> Preview.Card(title = "Mémoire : supprimer « ${ActionSummary.oneLine(target.text.take(60))}${if (target.text.length > 60) "…" else ""} »", before = cardValue(target.text), after = "(note supprimée)")
                id != null -> Preview.None("Note déjà supprimée.")
                else -> Preview.None("Note #${args["numero"]?.jsonPrimitive?.intOrNull} introuvable.")
            }
        }
        LABEL_STRENGTH -> {
            val change = strengthReplacement(args)
            // Mêmes contrôles qu'à l'écriture, avant la carte : une déclaration refusée revient tout de suite au coach.
            val check = if (change == null) "" else strength!!.label(date(args)!!, change.labelId, strengthLabels(args), dryRun = true)
            when {
                change == null -> Preview.None("Séance introuvable ou sans exercices déclarés : rien à remplacer.")
                !strengthSaved(check) -> Preview.None(check)
                change.before == change.after -> Preview.None("Exercices déjà à jour : rien à valider.")
                else -> Preview.Card(title = "Muscu du ${date(args)} : remplacer les exercices", before = change.before, after = change.after)
            }
        }
        SAVE_RACE_LESSONS -> {
            val race = args["race_id"]?.jsonPrimitive?.longOrNull?.let { db.races().get(it) }
            val new = lessons(args)
            when {
                race == null -> Preview.None("Course introuvable.")
                race.lessons.orEmpty() == new -> Preview.None("Leçons déjà à jour : rien à valider.")
                else -> Preview.Card(title = "Leçons de « ${ActionSummary.oneLine(race.name)} » : remplacer", before = lessonLines(race.lessons.orEmpty()), after = lessonLines(new))
            }
        }
        UPDATE_RACE -> {
            val race = args["id"]?.jsonPrimitive?.longOrNull?.let { db.races().get(it) }
            if (race == null) {
                Preview.None("Course introuvable.")
            } else {
                val (updated, warning) = updatedRace(race, args)
                val changes = raceFields(race).zip(raceFields(updated)).filter { (old, new) -> old != new }
                if (changes.isEmpty()) {
                    Preview.None("Course déjà à jour : aucune modification à valider.$warning")
                } else {
                    Preview.Card(
                        title = "Course « ${ActionSummary.oneLine(race.name)} » : " + changes.joinToString(", ") { it.first.first.lowercase() },
                        before = changes.joinToString("\n") { (old, _) -> "${old.first} : ${cardValue(old.second)}" },
                        after = changes.joinToString("\n") { (_, new) -> "${new.first} : ${cardValue(new.second)}" },
                        detail = warning.trim(),
                    )
                }
            }
        }
        BUILD_FRAME -> {
            val today = LocalDate.now()
            when (val request = frameRequest(args, today)) {
                is FrameRequest.Refused -> Preview.None(request.text)
                is FrameRequest.Ready -> runCatchingCancellable { FrameFlow.plan(db, request.race, request.runDays, today) }.fold(
                    onSuccess = { (frame, weeks) ->
                        val active = db.frames().active()
                        Preview.Card(
                            title = "Nouvelle charpente : " + FrameText.title(frame, weeks.size),
                            before = active?.let { "Charpente active : ${FrameText.title(it, db.frames().weeks(it.id).size)} (archivée si tu valides)" }
                                ?: "Aucune charpente active",
                            after = "${FrameText.title(frame, weeks.size)}, ${frame.runDays} jours de course, " +
                                "volume de départ ${frame.baseKm.fr(1)} km, pic ${frame.peakKm.fr(1)} km",
                            detail = frameText(frame, weeks),
                        )
                    },
                    onFailure = { Preview.None("Erreur : ${it.message}") },
                )
            }
        }
        ADAPT_FRAME -> {
            val today = LocalDate.now()
            when (val found = adaptation(today)) {
                is Adapt.Refused -> Preview.None(found.text)
                is Adapt.Ready -> Preview.Card(
                    title = "Charpente adaptée à ton volume : " + FrameAdapt.describe(found.value.trend),
                    before = FrameAdapt.lines(found.value.before),
                    after = FrameAdapt.lines(found.value.after),
                    detail = FrameAdapt.describe(found.value.trend) + ".\nAprès validation :\n" + FrameText.table(found.value.after),
                )
            }
        }
        else -> Preview.None("Erreur : $name ne passe pas par une carte à valider.")
    }

    /** Vrai si [result], renvoyé par [execute] pour un outil à valider, dit que l'écriture a eu lieu. */
    fun applied(name: String, result: String): Boolean = when (name) {
        UPDATE_PROFILE -> result.startsWith("Profil mis à jour")
        BUILD_FRAME -> result.startsWith("Charpente enregistrée")
        ADAPT_FRAME -> result.startsWith("Charpente adaptée")
        FORGET -> result.startsWith("Note ") && "supprimée" in result
        UPDATE_RACE -> result.startsWith("Course #")
        SAVE_RACE_LESSONS -> result.startsWith("Leçons enregistrées")
        LABEL_STRENGTH -> strengthSaved(result)
        else -> false
    }

    /** Vrai si [text], renvoyé par [preview] au moment du tap, dit que l'état demandé est déjà là : rien à écrire. */
    fun alreadyDone(name: String, text: String): Boolean = when (name) {
        UPDATE_PROFILE -> text.startsWith("Profil déjà à jour")
        FORGET -> text == "Note déjà supprimée."
        UPDATE_RACE -> text.startsWith("Course déjà à jour")
        SAVE_RACE_LESSONS -> text.startsWith("Leçons déjà à jour")
        LABEL_STRENGTH -> text.startsWith("Exercices déjà à jour")
        else -> false
    }

    private fun strengthSaved(result: String) = result.startsWith("Séance du") && "enregistrée :" in result.lineSequence().first()

    private fun profileValue(p: AthleteProfileEntity, key: String): String = when (key) {
        "goals" -> p.goals
        "target_race" -> p.targetRace
        "target_date" -> p.targetDate
        "level" -> p.level
        "weekly_volume" -> p.weeklyVolume
        "availability" -> p.availability
        "injuries" -> p.injuries
        "preferences" -> p.preferences
        "zones" -> p.zones
        "notes" -> p.notes
        else -> ""
    }

    private sealed interface Adapt {
        data class Refused(val text: String) : Adapt
        data class Ready(val value: FrameFlow.Adaptation) : Adapt
    }

    /** Adaptation de la charpente à proposer, ou la raison de ne pas le faire. */
    private suspend fun adaptation(today: LocalDate): Adapt {
        if (db.frames().active() == null) return Adapt.Refused("Erreur : aucune charpente active (build_frame d'abord).")
        // Hausse : jamais pendant un statut en cours ([FrameFlow.adaptation] n'en signale alors aucune).
        val status = AthleteStatus.active(db.status().current(), today)
        val found = FrameFlow.adaptation(db, today)
            ?: return if (status != null) Adapt.Refused("Statut en cours (malade, voyage ou reprise) : pas de hausse de la charpente avant la fin.") else Adapt.Refused("Aucun écart répété entre le volume couru et la charpente : rien à adapter ($ADJUST_WEEK pour une seule semaine).")
        return when {
            found.after.isEmpty() -> Adapt.Refused("${FrameAdapt.describe(found.trend)}. Aucune semaine à venir à changer : la charpente reste.")
            else -> Adapt.Ready(found)
        }
    }

    private sealed interface FrameRequest {
        data class Refused(val text: String) : FrameRequest

        /** [race] null : base de 4 semaines. */
        data class Ready(val race: RaceEntity?, val runDays: Int) : FrameRequest
    }

    /** Demande de charpente lue dans [args] : course visée et jours de course, ou la raison du refus. */
    private suspend fun frameRequest(args: JsonObject, today: LocalDate): FrameRequest {
        val runDays = args["run_days"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toInt()
        val raceId = args["race_id"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
        val base = args["base"]?.jsonPrimitive?.contentOrNull == "true"
        val race = when {
            base -> null
            raceId != null -> db.races().get(raceId)
            else -> RaceLabels.nextTarget(db.races().all(), today)
        }
        return when {
            runDays == null -> FrameRequest.Refused("Erreur : run_days requis (jours de course par semaine).")
            !base && raceId != null && race == null -> FrameRequest.Refused("Erreur : course #$raceId introuvable.")
            !base && race == null -> FrameRequest.Refused(
                "Aucune course A à venir : ajoute la course visée (add_race, priorité A) puis rappelle $BUILD_FRAME, ou demande une base (base = true).",
            )
            else -> FrameRequest.Ready(race, runDays.coerceIn(2, 7))
        }
    }

    /** Charpente en clair : titre, jours de course, volumes, points à signaler, puis toutes les semaines. */
    private fun frameText(frame: com.timot.coroscoach.data.db.PlanFrameEntity, weeks: List<com.timot.coroscoach.data.db.FrameWeekEntity>): String = buildString {
        appendLine("${FrameText.title(frame, weeks.size)}, ${frame.runDays} jours de course, volume de départ ${frame.baseKm.fr(1)} km, pic ${frame.peakKm.fr(1)} km.")
        frame.notes.takeIf { it.isNotBlank() }?.let { appendLine("À signaler : " + it.lines().joinToString(" ")) }
        append(FrameText.table(weeks))
    }

    /** [frozenMemories] : mémoire telle qu'affichée au début du tour (numéros de forget_memory). */
    suspend fun execute(name: String, args: JsonObject, frozenMemories: List<MemoryEntity>? = null): String = when (name) {
        UPDATE_PROFILE -> {
            val current = db.profile().get() ?: AthleteProfileEntity()
            // Champ plafonné : une donnée piégée lue par le modèle ne peut pas remplir durablement le profil.
            fun v(key: String, old: String) = args[key]?.jsonPrimitive?.contentOrNull?.take(PROFILE_FIELD_MAX) ?: old
            val updated = current.copy(
                goals = v("goals", current.goals),
                targetRace = v("target_race", current.targetRace),
                targetDate = v("target_date", current.targetDate),
                level = v("level", current.level),
                weeklyVolume = v("weekly_volume", current.weeklyVolume),
                availability = v("availability", current.availability),
                injuries = v("injuries", current.injuries),
                preferences = v("preferences", current.preferences),
                zones = v("zones", current.zones),
                notes = v("notes", current.notes),
                updatedAt = System.currentTimeMillis(),
            )
            db.profile().upsert(updated)
            "Profil mis à jour."
        }
        REMEMBER -> {
            val note = args["note"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val all = db.memories().all()
            val duplicate = MemoryBook.duplicate(all, note)
            when {
                note.isEmpty() -> "Erreur : note vide."
                note.length > MEMORY_NOTE_MAX -> "Erreur : note trop longue (${note.length} caractères, $MEMORY_NOTE_MAX au plus) : résume le fait durable en une phrase."
                duplicate != null -> "Déjà en mémoire (#${duplicate.first}) : ${duplicate.second.text}. Rien n'est ajouté ; pour la préciser, forget_memory, puis remember une fois la suppression validée."
                all.size >= MemoryBook.MAX -> "Mémoire pleine (${MemoryBook.MAX} notes) : supprime d'abord une note obsolète ou fusionne-en deux (forget_memory), puis réessaie une fois la suppression validée."
                else -> {
                    db.memories().insert(MemoryEntity(text = note))
                    "Mémorisé (#${all.size + 1})."
                }
            }
        }
        FORGET -> {
            // Numéro affiché (#n) ; « id » accepté pour les anciens échanges.
            val number = (args["numero"] ?: args["id"])?.jsonPrimitive?.intOrNull
            // Carte validée : la note désignée par son identifiant ([pin]), son numéro a pu changer depuis.
            val noteId = args[NOTE_ID]?.jsonPrimitive?.longOrNull
            val target = if (noteId != null) db.memories().all().firstOrNull { it.id == noteId }
            else number?.let { MemoryBook.byNumber(frozenMemories ?: db.memories().all(), it) }
            when {
                target == null -> "Note #$number introuvable."
                db.memories().delete(target.id) > 0 -> "Note #$number supprimée : ${target.text}. Les autres numéros restent valables jusqu'à la fin de ta réponse."
                else -> "Note #$number déjà supprimée."
            }
        }
        GET_RUNNING_FORM -> {
            val today = LocalDate.now()
            val weeks = args["weeks"]?.jsonPrimitive?.intOrNull?.coerceIn(4, RunningForm.HISTORY_WEEKS.toInt()) ?: RunningForm.HISTORY_WEEKS.toInt()
            val forms = db.runningForm().since(today.minusWeeks(RunningForm.HISTORY_WEEKS).toString())
            RunningForm.describe(forms, today, detailSince = today.minusWeeks(weeks.toLong()))
        }
        GET_WEEKLY -> {
            val limit = args["limit"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 12) ?: 4
            db.weeklySummaries().recent(limit).joinToString("\n\n") { "Semaine du ${it.weekStart} :\n${it.summary}" }
                .ifEmpty { "Aucun bilan enregistré." }
        }
        SAVE_WEEKLY -> {
            val week = args["week_start"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val summary = args["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (week.isBlank() || summary.isBlank()) {
                "Erreur : week_start et summary requis."
            } else {
                db.weeklySummaries().insert(WeeklySummaryEntity(weekStart = week, summary = summary))
                "Bilan enregistré."
            }
        }
        REFRESH_SNAPSHOT -> refreshSnapshot() ?: "COROS indisponible."
        SAVE_RACE_LESSONS -> {
            val race = args["race_id"]?.jsonPrimitive?.longOrNull?.let { db.races().get(it) }
            val lessons = lessons(args)
            when {
                race == null -> "Course introuvable."
                lessons.isEmpty() -> "Erreur : lessons vide."
                else -> {
                    db.races().update(race.copy(lessons = lessons))
                    "Leçons enregistrées pour « ${race.name} »."
                }
            }
        }
        WEATHER -> weather?.forecast(
            location = args["location"]?.jsonPrimitive?.contentOrNull,
            days = args["days"]?.jsonPrimitive?.intOrNull ?: 7,
            date = args["date"]?.jsonPrimitive?.contentOrNull,
            fromHour = args["from_hour"]?.jsonPrimitive?.intOrNull,
            toHour = args["to_hour"]?.jsonPrimitive?.intOrNull,
        ) ?: "Météo indisponible."
        GET_STRENGTH, LABEL_STRENGTH -> {
            val date = args["date"]?.jsonPrimitive?.contentOrNull?.trim()?.let { runCatchingCancellable { LocalDate.parse(it) }.getOrNull() }
            val labelId = args["label_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            when {
                strength == null -> "Détail des séances de muscu indisponible."
                date == null -> "Erreur : date (YYYY-MM-DD) requise."
                name == GET_STRENGTH -> strength.describe(date, labelId)
                else -> {
                    strength.label(date, labelId, strengthLabels(args))
                }
            }
        }
        LABEL_SESSION -> {
            val date = args["date"]?.jsonPrimitive?.contentOrNull?.trim()?.let { runCatchingCancellable { LocalDate.parse(it) }.getOrNull() }
            val kind = args["kind"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            when {
                sessions == null -> "Étiquetage des séances indisponible."
                date == null -> "Erreur : date (YYYY-MM-DD) requise."
                kind.isEmpty() -> "Erreur : kind requis."
                else -> sessions.label(
                    date,
                    args["label_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                    kind,
                    args["structure"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
        }
        HYDRATION -> {
            val duration = args["duration_hours"]?.jsonPrimitive?.doubleOrNull
            val temperature = args["temperature_c"]?.jsonPrimitive?.doubleOrNull
            if (duration == null || temperature == null || duration <= 0) {
                "Erreur : duration_hours et temperature_c requis."
            } else {
                val intensity = Hydration.Intensity.parse(args["intensity"]?.jsonPrimitive?.contentOrNull)
                val bottle = args["bottle_ml"]?.jsonPrimitive?.intOrNull?.coerceIn(300, 1500) ?: 750
                val plan = Hydration.estimate(
                    durationHours = duration,
                    temperatureC = temperature,
                    humidityPct = args["humidity_pct"]?.jsonPrimitive?.intOrNull,
                    intensity = intensity,
                    bodyWeightKg = args["body_weight_kg"]?.jsonPrimitive?.doubleOrNull,
                    bottleMl = bottle,
                )
                val sport = Fueling.parseSport(args["sport"]?.jsonPrimitive?.contentOrNull)
                Hydration.describe(plan, duration, temperature, intensity, bottle) + "\n\n" +
                    Fueling.describe(Fueling.plan(sport, duration, plan, intensity, bottle), sport, duration)
            }
        }
        ADD_RACE -> {
            val raceName = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val date = args["date"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (raceName.isEmpty() || runCatchingCancellable { LocalDate.parse(date) }.isFailure) {
                "Erreur : name et date (YYYY-MM-DD) requis."
            } else {
                val (race, warning) = withResult(
                    RaceEntity(
                        name = raceName,
                        date = date,
                        distanceKm = args["distance_km"]?.jsonPrimitive?.doubleOrNull,
                        goal = args["goal"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        priority = args["priority"]?.jsonPrimitive?.contentOrNull?.uppercase()?.takeIf { it in setOf("A", "B", "C") } ?: "B",
                        notes = args["notes"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    ),
                    args,
                )
                // Même jour, même type (triathlon ou non) : déjà là (calendrier COROS, Courses › Passées, ou ignorée).
                val known = db.races().all().firstOrNull { it.date == date && RaceHistory.isTriathlon(it) == RaceHistory.isTriathlon(race) }
                if (known != null) {
                    "Erreur : course déjà enregistrée le $date (#${known.id} ${known.name}" + (if (known.dismissed) ", ignorée" else "") +
                        ") : mets-la à jour avec update_race."
                } else {
                    val id = db.races().insert(race)
                    "Course ajoutée (#$id)" + (RaceResults.summary(race)?.let { " : $it" } ?: "") + "." + warning
                }
            }
        }
        UPDATE_RACE -> {
            val race = args["id"]?.jsonPrimitive?.longOrNull?.let { db.races().get(it) }
            if (race == null) {
                "Course introuvable."
            } else {
                val (updated, warning) = updatedRace(race, args)
                db.races().update(updated)
                "Course #${race.id} mise à jour" + (RaceResults.summary(updated)?.takeIf { updated != race }?.let { " : $it" } ?: "") + "." + warning
            }
        }
        BUILD_FRAME -> {
            val today = LocalDate.now()
            when (val request = frameRequest(args, today)) {
                is FrameRequest.Refused -> request.text
                is FrameRequest.Ready -> runCatchingCancellable { FrameFlow.create(db, request.race, request.runDays, today) }.fold(
                    onSuccess = { (frame, weeks) -> "Charpente enregistrée et active (onglet Plan) : " + frameText(frame, weeks) },
                    onFailure = { "Erreur : ${it.message}" },
                )
            }
        }
        ADAPT_FRAME -> {
            val today = LocalDate.now()
            when (val found = adaptation(today)) {
                is Adapt.Refused -> found.text
                is Adapt.Ready -> {
                    FrameFlow.adapt(db, found.value, today)
                    "Charpente adaptée (onglet Plan) : ${FrameAdapt.describe(found.value.trend)}. ${found.value.after.size} semaine(s) recalculée(s)."
                }
            }
        }
        ADJUST_WEEK -> {
            val today = LocalDate.now()
            fun text(key: String) = args[key]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val frame = db.frames().active()
            val start = text("week_start")?.let { runCatchingCancellable { PlanRules.monday(LocalDate.parse(it)) }.getOrNull() } ?: FramePlanner.start(today)
            val week = frame?.let { f -> db.frames().weeks(f.id).firstOrNull { it.weekStart == start.toString() } }
            val request = AdjustTargets.Request(
                volumeKm = text("volume_km")?.replace(',', '.')?.toDoubleOrNull(),
                longRunMin = text("long_run_min")?.toDoubleOrNull()?.toInt(),
                thresholdSec = text("threshold_pace")?.let(FitnessParser::seconds),
                reason = text("reason").orEmpty(),
            )
            when {
                frame == null -> "Erreur : aucune charpente active (build_frame d'abord)."
                week == null -> "Erreur : la charpente n'a pas de semaine du lundi $start."
                else -> {
                    val errors = AdjustTargets.check(week, FrameFlow.paces(db, today)?.thresholdSec, request)
                    if (errors.isNotEmpty()) {
                        "Ajustement refusé : ${errors.joinToString(" ; ")}. Les cibles restent : ${FrameText.line(week)}."
                    } else {
                        val updated = AdjustTargets.apply(week, request)
                        db.frames().updateWeek(updated)
                        "Cibles ajustées pour la semaine du $start : ${FrameText.line(updated)}. Les séances proposées doivent les respecter."
                    }
                }
            }
        }
        FIND_RACES -> {
            val finder = raceFinder
            if (finder == null) {
                "Indisponible : historique COROS non accessible."
            } else {
                val today = LocalDate.now()
                val since = args["since"]?.jsonPrimitive?.contentOrNull?.trim()?.let { runCatchingCancellable { LocalDate.parse(it) }.getOrNull() }
                finder.find(since ?: today.minusMonths(12), today)
            }
        }
        else -> "Outil local inconnu : $name"
    }

    /** Sport, format, temps officiel ou montre et temps intermédiaires fournis par le coach ; signale un temps illisible. */
    private fun withResult(race: RaceEntity, args: JsonObject): Pair<RaceEntity, String> {
        val unreadable = mutableListOf<String>()
        fun str(key: String) = args[key]?.jsonPrimitive?.contentOrNull?.trim()
        val format = str("tri_format")?.let { RaceHistory.TriFormat.of(it)?.key } ?: race.triFormat
        val sport = str("sport")?.lowercase()?.takeIf { it in RACE_SPORTS }
            ?: if (format != null) RaceHistory.SPORT_TRIATHLON else race.sport
        val gain = args["elevation_gain_m"]?.jsonPrimitive?.doubleOrNull?.roundToInt()?.takeIf { it in 0..RaceHistory.MAX_GAIN_M } ?: race.elevationGainM
        val base = race.copy(sport = sport, triFormat = format, elevationGainM = gain)
        val tri = RaceHistory.TriFormat.of(base.triFormat)
        fun time(key: String, old: Int?, km: Double?, leg: RaceHistory.Leg): Int? {
            val text = str(key) ?: return old
            if (text.isEmpty()) return null
            return RaceHistory.parseTime(text, km, leg) ?: old.also { unreadable += "$key « $text »" }
        }
        val triathlon = RaceHistory.isTriathlon(base)
        val totalKm = RaceHistory.parsingKm(base)
        val totalLeg = if (triathlon) RaceHistory.Leg.TRIATHLON else RaceHistory.Leg.RUN
        val result = base.copy(
            officialSeconds = time("official_time", base.officialSeconds, totalKm, totalLeg),
            resultSeconds = time("watch_time", base.resultSeconds, totalKm, totalLeg),
            swimSeconds = time("swim_time", base.swimSeconds, tri?.swimKm, RaceHistory.Leg.SWIM),
            t1Seconds = time("t1_time", base.t1Seconds, null, RaceHistory.Leg.TRANSITION),
            bikeSeconds = time("bike_time", base.bikeSeconds, tri?.bikeKm, RaceHistory.Leg.BIKE),
            t2Seconds = time("t2_time", base.t2Seconds, null, RaceHistory.Leg.TRANSITION),
            runSeconds = time("run_time", base.runSeconds, tri?.runKm, RaceHistory.Leg.RUN),
        )
        return result to (if (unreadable.isEmpty()) "" else " Temps illisibles, ignorés : ${unreadable.joinToString(", ")}.")
    }

    companion object {
        const val UPDATE_PROFILE = "update_athlete_profile"

        /** Plafonds d'écriture sans validation (choix de l'app) : un champ de profil, une note de mémoire. */
        const val PROFILE_FIELD_MAX = 500
        const val MEMORY_NOTE_MAX = 300

        const val REMEMBER = "remember"
        const val FORGET = "forget_memory"
        const val GET_WEEKLY = "get_weekly_summaries"
        const val SAVE_WEEKLY = "save_weekly_summary"
        const val REFRESH_SNAPSHOT = "refresh_coros_snapshot"
        const val ADD_RACE = "add_race"
        const val UPDATE_RACE = "update_race"
        const val WEATHER = "get_weather_forecast"
        const val SAVE_RACE_LESSONS = "save_race_lessons"
        const val HYDRATION = "estimate_hydration"
        const val GET_STRENGTH = "get_strength_session"
        const val LABEL_STRENGTH = "label_strength_session"
        const val LABEL_SESSION = "label_session"
        const val GET_RUNNING_FORM = "get_running_form"
        const val FIND_RACES = "find_past_races"
        const val BUILD_FRAME = "build_frame"

        /**
         * Outils locaux qui ne s'exécutent qu'après validation de l'athlète (carte avant / après, comme une écriture
         * COROS) : ils remplacent ou suppriment une donnée durable que rien d'autre ne permet de retrouver. Les ajouts
         * (note, course, bilan, premières leçons, première déclaration de muscu : [needsApproval]) et l'ajustement borné d'une semaine s'exécutent directement, tracés dans la
         * discussion ([audit]).
         */
        val NEEDS_APPROVAL = setOf(UPDATE_PROFILE, BUILD_FRAME, ADAPT_FRAME, FORGET, UPDATE_RACE, SAVE_RACE_LESSONS, LABEL_STRENGTH)

        /** Identifiant de la note visée, posé par l'app sur la carte ([pin]). */
        private const val NOTE_ID = "note_id"
        const val ADJUST_WEEK = "adjust_week_targets"
        const val ADAPT_FRAME = "adapt_frame"

        val RACE_SPORTS = listOf(RaceHistory.SPORT_RUN, RaceHistory.SPORT_TRAIL, RaceHistory.SPORT_TRIATHLON, RaceHistory.SPORT_BACKYARD)

        /** Temps intermédiaires d'un triathlon : clé de l'outil → libellé. */
        val TRI_SPLITS = listOf(
            "swim_time" to "de natation",
            "t1_time" to "de transition T1",
            "bike_time" to "de vélo",
            "t2_time" to "de transition T2",
            "run_time" to "de course à pied",
        )
    }
}
