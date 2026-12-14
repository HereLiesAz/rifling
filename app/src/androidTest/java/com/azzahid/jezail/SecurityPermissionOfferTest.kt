package com.azzahid.jezail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azzahid.jezail.core.data.models.PermissionStatus
import com.azzahid.jezail.ui.screens.PermissionOffer
import com.azzahid.jezail.ui.screens.SecurityOffers
import compose.conveyance.ConveySystem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises presentation and callbacks without modifying real permissions or authentication. */
@RunWith(AndroidJUnit4::class)
class SecurityPermissionOfferTest {
    @get:Rule val compose = createComposeRule()

    @Test fun authenticationReportsTheActualSettingAndInvokesTheInverse() {
        val enabled = mutableStateOf(false)
        val calls = mutableListOf<Boolean>()
        compose.setContent {
            ConveySystem {
                SecurityOffers(enabled.value, "123456", { calls.add(it); enabled.value = it }, {})
            }
        }
        compose.onNodeWithText("Authentication off · Enable (require pairing)").performClick()
        compose.onNodeWithText("Authentication on · Disable (allow unauthenticated access)").performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), calls) }
    }

    @Test fun permissionRetainsItsResultAndDoesNotRequestAgainAfterGrant() {
        val granted = mutableStateOf(false)
        val pending = mutableStateOf<String?>(null)
        val denied = mutableStateOf(false)
        var requests = 0
        compose.setContent {
            ConveySystem {
                PermissionOffer(
                    PermissionStatus("test.permission", granted.value, true, "Example permission", "Example purpose"),
                    pending.value,
                    denied.value,
                    onRequest = { requests++; pending.value = "test.permission" }
                )
            }
        }
        compose.onNodeWithText("Request permission").performClick()
        compose.onNodeWithText("Waiting for Android").assertExists()
        compose.runOnIdle { pending.value = null; denied.value = true }
        compose.onNodeWithText("Not granted · Retry").performClick()
        compose.runOnIdle { pending.value = null; granted.value = true }
        compose.onNodeWithText("Granted").assertExists()
        compose.onNodeWithText("Request permission").assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, requests) }
    }
}
