package com.timot.coroscoach

import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Horloge système au fuseau courant du téléphone, relu à chaque appel : [Clock.systemDefaultZone] garde celui du
 * lancement, et « aujourd'hui » serait faux après un voyage tant que l'app n'a pas redémarré.
 */
object LiveZoneClock : Clock() {
    override fun getZone(): ZoneId = ZoneId.systemDefault()
    override fun withZone(zone: ZoneId): Clock = system(zone)
    override fun instant(): Instant = Instant.now()
}
