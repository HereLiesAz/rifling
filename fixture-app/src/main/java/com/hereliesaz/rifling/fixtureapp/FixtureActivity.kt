package com.hereliesaz.rifling.fixtureapp

import android.app.Activity
import android.os.Bundle

/**
 * A deliberately empty, never-obfuscated fixture app (P2.7/P6.2): a known target with three build variants
 * (debug, release, profileableRelease) for a future collector test to install and classify by build kind. Does
 * nothing else; there is nothing here for a test to assert against beyond the installed build's own flags.
 */
class FixtureActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(ObfuscationTarget().sumOfSquares(3, 4) == 25)
    }
}
