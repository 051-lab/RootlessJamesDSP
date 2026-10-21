package me.timschneeberger.rootlessjamesdsp.service

/** A failed join must leave the old producer's shutdown request intact. */
internal inline fun restartAfterProducerStopped(stop: () -> Boolean, restart: () -> Unit): Boolean {
    if (!stop()) return false
    restart()
    return true
}
