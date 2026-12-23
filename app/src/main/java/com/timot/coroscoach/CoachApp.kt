package com.timot.coroscoach

import android.app.Application
import com.timot.coroscoach.data.ExportWriter
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.work.Notifier
import com.timot.coroscoach.work.UpgradeTasks
import com.timot.coroscoach.work.WorkScheduler
import kotlinx.coroutines.launch

open class CoachApp : Application() {
    lateinit var container: AppContainer
        private set

    /** Tests : conteneur sans Keystore ni réseau. */
    protected open fun createContainer(): AppContainer = AppContainer(this)

    override fun onCreate() {
        super.onCreate()
        container = createContainer()
        Notifier.createChannel(this)
        startUp()
    }

    /** Reprise des tours interrompus, état COROS, tâches planifiées. */
    protected open fun startUp() {
        container.appScope.launch {
            // Chaque étape à part : une base ou un Keystore en erreur ne doit pas empêcher de planifier les tâches.
            step("reprise des envois interrompus") { container.runner.recoverInterrupted() }
            step("état COROS") { container.corosAuth.restore() }
            // Courses en double et titres sans date déjà en base : avant les tâches, qui en tirent les allures.
            runCatchingCancellable { UpgradeTasks.runOnce(this@CoachApp, container.db) }
            WorkScheduler.apply(this@CoachApp, container.settings.current(), replace = false)
            runCatchingCancellable { WorkScheduler.realign(this@CoachApp, container.settings.current()) }
            // Anciens exports de santé restés dans Téléchargements/CoachCOROS : supprimés une fois.
            runCatchingCancellable { ExportWriter.purgeLegacyOnce(this@CoachApp) }
        }
    }

    private suspend fun step(name: String, block: suspend () -> Unit) {
        runCatchingCancellable { block() }.onFailure { e ->
            runCatchingCancellable { container.techLog.note("Démarrage", "erreur", "$name : " + TechLog.describe(e)) }
        }
    }
}
