package com.azzahid.jezail

import com.azzahid.jezail.core.services.RootAvailabilityProbe
import org.junit.Assert.assertEquals
import org.junit.Test

class RootAvailabilityProbeTest {
    @Test fun cachedShellIsAuthoritativeWhenPresent() {
        assertEquals(true, RootAvailabilityProbe.resolve(true, false))
        assertEquals(false, RootAvailabilityProbe.resolve(false, true))
    }

    @Test fun appGrantIsUsedBeforeShellInitializationAndUnknownIsPreserved() {
        assertEquals(true, RootAvailabilityProbe.resolve(null, true))
        assertEquals(false, RootAvailabilityProbe.resolve(null, false))
        assertEquals(null, RootAvailabilityProbe.resolve(null, null))
    }
}
