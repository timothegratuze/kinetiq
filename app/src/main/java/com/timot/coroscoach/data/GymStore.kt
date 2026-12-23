package com.timot.coroscoach.data

import android.content.Context
import com.timot.coroscoach.agent.GymSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Séance en cours à la salle, une seule à la fois, écrite à chaque changement : écran verrouillé, app fermée par le
 * système ou téléphone redémarré, les séries déjà faites sont retrouvées. Vidée une fois la séance enregistrée.
 */
class GymStore(private val read: () -> String?, private val write: (String?) -> Unit, private val writeNow: (String?) -> Unit = write) {
    private val _session = MutableStateFlow(read()?.let { text -> runCatching { json.decodeFromString(GymSession.serializer(), text) }.getOrNull() })
    val session: StateFlow<GymSession?> = _session.asStateFlow()

    private val _saving = MutableStateFlow(false)

    /** Enregistrement en cours : la séance ne change plus, sinon une série notée entre-temps serait effacée avec elle. */
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    /** Change la séance et rend le résultat ; l'écran et les boutons de la notification passent tous par ici. */
    @Synchronized
    fun update(change: (GymSession?) -> GymSession?): GymSession? {
        if (!_saving.value) set(change(_session.value))
        return _session.value
    }

    /** Fige la séance pour l'enregistrer ; null s'il n'y en a pas, ou si un enregistrement est déjà en cours. */
    @Synchronized
    fun freeze(): GymSession? = _session.value.takeIf { !_saving.value }?.also { _saving.value = true }

    /**
     * Séance figée gardée avec ce que l'enregistrement en a appris ([GymSession.before]), écrite sur le disque avant de
     * rendre la main : en différé, une coupure juste après l'écriture en base ferait compter les séries deux fois.
     */
    @Synchronized
    fun keep(session: GymSession) = set(session, writeNow)

    /** Fin de l'enregistrement : il reste [left], null une fois la séance enregistrée. */
    @Synchronized
    fun release(left: GymSession?) {
        set(left)
        _saving.value = false
    }

    private fun set(changed: GymSession?, write: (String?) -> Unit = this.write) {
        if (changed == _session.value) return
        write(changed?.let { json.encodeToString(GymSession.serializer(), it) })
        _session.value = changed
    }

    companion object {
        private const val KEY = "session"
        private val json = Json { ignoreUnknownKeys = true }

        fun of(context: Context): GymStore {
            val prefs = context.getSharedPreferences("gym_session", Context.MODE_PRIVATE)
            return GymStore(
                read = { prefs.getString(KEY, null) },
                write = { text -> prefs.edit().putString(KEY, text).apply() },
                writeNow = { text -> check(prefs.edit().putString(KEY, text).commit()) { "stockage du téléphone indisponible" } },
            )
        }
    }
}
