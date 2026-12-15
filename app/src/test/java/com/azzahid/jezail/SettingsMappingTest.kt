package com.azzahid.jezail

import com.azzahid.jezail.ui.app.PermissionFact
import com.azzahid.jezail.ui.app.PermissionProgress
import com.azzahid.jezail.ui.app.RetentionText
import com.azzahid.jezail.ui.app.SettingsMessageActions
import com.azzahid.jezail.ui.app.permissionRows
import com.azzahid.jezail.ui.app.permissionWhy
import com.azzahid.jezail.ui.app.settingsMessage
import com.azzahid.jezail.ui.app.versionLabel
import com.azzahid.jezail.ui.model.PermissionGrant
import com.azzahid.jezail.ui.model.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMappingTest {

    private val notifications = "android.permission.POST_NOTIFICATIONS"
    private val phone = "android.permission.READ_PHONE_STATE"

    private fun facts(notificationsGranted: Boolean = false, phoneGranted: Boolean = false) = listOf(
        PermissionFact(notifications, "Notifications", notificationsGranted),
        PermissionFact(phone, "Read Phone State", phoneGranted),
    )

    private fun grants(progress: PermissionProgress, f: List<PermissionFact> = facts()) =
        permissionRows(f, progress).associate { it.id to it.grant }

    @Test fun belowApi33ThereAreNoRowsAtAll() {
        assertEquals(emptyList<Any>(), permissionRows(emptyList(), PermissionProgress()))
    }

    @Test fun anUnaskedPermissionCanBeRequestedAndAGrantedOneIsGranted() {
        val rows = grants(PermissionProgress(), facts(notificationsGranted = true))
        assertEquals(PermissionGrant.Granted, rows.getValue(notifications))
        assertEquals(PermissionGrant.NotGranted, rows.getValue(phone))
    }

    @Test fun aRequestInFlightShowsAsRequestedOnlyForThatPermission() {
        val rows = grants(PermissionProgress().requested(notifications))
        assertEquals(PermissionGrant.Requested, rows.getValue(notifications))
        assertEquals(PermissionGrant.NotGranted, rows.getValue(phone))
    }

    @Test fun aFirstRefusalCanBeRetriedAndASecondIsPermanent() {
        // Android 13: after the first "Don't allow" it still shows the rationale (can ask again); after the second it does not.
        val firstRefusal = PermissionProgress().requested(notifications).answered(granted = false, canAskAgain = true)
        assertEquals(PermissionGrant.NotGranted, grants(firstRefusal).getValue(notifications))
        val secondRefusal = firstRefusal.requested(notifications).answered(granted = false, canAskAgain = false)
        assertEquals(PermissionGrant.PermanentlyDenied, grants(secondRefusal).getValue(notifications))
        assertEquals(PermissionGrant.NotGranted, grants(secondRefusal).getValue(phone))
    }

    @Test fun requestingAgainClearsAPermanentDenialWhileTheDialogIsUp() {
        val denied = PermissionProgress().requested(notifications).answered(false, false)
        assertEquals(PermissionGrant.Requested, grants(denied.requested(notifications)).getValue(notifications))
    }

    @Test fun aGrantClearsRequestAndDenial() {
        val granted = PermissionProgress().requested(notifications).answered(granted = true, canAskAgain = false)
        assertEquals(PermissionProgress(), granted)
    }

    @Test fun anAnswerWithNoRequestChangesNothing() {
        assertEquals(PermissionProgress(), PermissionProgress().answered(false, false))
    }

    @Test fun grantingInAndroidsSettingsClearsAPermanentDenialOnTheNextRead() {
        val denied = PermissionProgress().requested(notifications).answered(false, false)
        val reconciled = denied.reconciled(facts(notificationsGranted = true))
        assertTrue(reconciled.permanentlyDenied.isEmpty())
        assertEquals(PermissionGrant.Granted, grants(reconciled, facts(notificationsGranted = true)).getValue(notifications))
    }

    @Test fun reconcileKeepsADenialForAPermissionStillNotGranted() {
        val denied = PermissionProgress().requested(notifications).answered(false, false)
        assertEquals(setOf(notifications), denied.reconciled(facts(phoneGranted = true)).permanentlyDenied)
    }

    @Test fun everyPermissionExplainsItselfAndPhoneStateIsHonestAboutItsUse() {
        assertTrue(permissionWhy(notifications).contains("recording"))
        assertTrue(permissionWhy(phone).contains("Nothing on these screens uses it"))
        assertEquals("Requested by this app.", permissionWhy("android.permission.OTHER"))
    }

    private val requested = mutableListOf<String>()
    private var opened = 0
    private val actions = SettingsMessageActions({ requested += it }, { opened++ })

    @Test fun notificationsOffIsAnAttentionWithAnAllowAction() {
        val rows = permissionRows(facts(), PermissionProgress())
        val message = settingsMessage(rows, true, actions)!!
        assertEquals(UiMessage.Kind.Attention, message.kind)
        assertEquals("Allow", message.action?.label)
        message.action!!.onInvoke()
        assertEquals(listOf(notifications), requested)
    }

    @Test fun aPermanentlyDeniedNotificationOffersTheAppSettingsInstead() {
        val rows = permissionRows(facts(), PermissionProgress().requested(notifications).answered(false, false))
        val message = settingsMessage(rows, true, actions)!!
        assertEquals("Open app settings", message.action?.label)
        message.action!!.onInvoke()
        assertEquals(1, opened)
    }

    @Test fun noMessageWhenGrantedWhileRequestingOrBelowApi33() {
        assertNull(settingsMessage(permissionRows(facts(notificationsGranted = true), PermissionProgress()), true, actions))
        assertNull(settingsMessage(permissionRows(facts(), PermissionProgress().requested(notifications)), true, actions))
        assertNull(settingsMessage(emptyList(), false, actions))
    }

    @Test fun aTransientMessageWinsWhileItLasts() {
        val saved = UiMessage(UiMessage.Kind.Done, RetentionText.keepSaved(5))
        assertEquals(saved, settingsMessage(permissionRows(facts(), PermissionProgress()), true, actions, saved))
    }

    @Test fun retentionTextSaysWhatWasSavedAndWhatIsAccepted() {
        assertEquals("Saved. The newest 5 exported recordings are kept.", RetentionText.keepSaved(5))
        assertEquals("Saved. No exported recordings are kept.", RetentionText.keepSaved(0))
        assertEquals("Saved. Recordings no longer expire by age.", RetentionText.daysSaved(0))
        assertEquals("Saved. Recordings older than 30 days are deleted.", RetentionText.daysSaved(30))
        assertEquals("Enter a whole number from 0 to 200.", RetentionText.keepRefused)
        assertEquals("Enter a whole number from 0 to 3650.", RetentionText.daysRefused)
    }

    @Test fun aMissingVersionIsUnknownNotBlank() {
        assertEquals("1.2.3.4", versionLabel(" 1.2.3.4 "))
        assertEquals("unknown", versionLabel(null))
        assertEquals("unknown", versionLabel("  "))
    }
}
