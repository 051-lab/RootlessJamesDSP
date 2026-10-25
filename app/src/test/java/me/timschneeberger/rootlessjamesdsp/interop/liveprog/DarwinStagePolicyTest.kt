package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import me.timschneeberger.rootlessjamesdsp.interop.DarwinStagePolicy
import org.junit.Assert.*
import org.junit.Test

class DarwinStagePolicyTest {
    @Test fun externalOwnerSuppressesPreviouslyComputedMainStageIntents() {
        assertFalse(DarwinStagePolicy.mainEnabled(true, true))
        assertEquals(0f, DarwinStagePolicy.mainGain(-6f, true), 0f)
    }
    @Test fun releasedOwnershipPreservesRequestedEnableAndGain() {
        assertTrue(DarwinStagePolicy.mainEnabled(true, false))
        assertFalse(DarwinStagePolicy.mainEnabled(false, false))
        assertEquals(-6f, DarwinStagePolicy.mainGain(-6f, false), 0f)
    }
}
