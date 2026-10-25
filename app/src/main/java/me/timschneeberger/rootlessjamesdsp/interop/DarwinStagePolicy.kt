package me.timschneeberger.rootlessjamesdsp.interop

/** Apply current ownership when a previously computed ordinary control finally executes. */
internal object DarwinStagePolicy {
    fun mainEnabled(requested: Boolean, externalOwner: Boolean) = requested && !externalOwner
    fun mainGain(requested: Float, externalOwner: Boolean) = if (externalOwner) 0f else requested
}
