package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.ActionApprovals
import com.azzahid.jezail.core.assistant.ActionProposals
import com.azzahid.jezail.core.assistant.ApprovedAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.5: a model may only suggest narrow actions on owned targets; nothing runs without exact, one-shot approval. */
class ApprovedActionsTest {

    private val owned = setOf("com.example.debugapp", "com.example.other")

    private fun doc(vararg actions: String) = """{"actions":[${actions.joinToString(",")}]}"""
    private val start = """{"type":"start_recording","package":"com.example.debugapp","ui":true,"logcat":false}"""
    private val analyze = """{"type":"analyze_installed_apks","package":"com.example.other"}"""

    @Test
    fun `allowlisted actions on owned targets are accepted as proposals`() {
        val r = ActionProposals.parse(doc(start, analyze), owned)
        assertEquals(0, r.rejected)
        assertEquals(
            listOf(
                ApprovedAction.StartRecording("com.example.debugapp", captureUi = true, captureLogcat = false),
                ApprovedAction.AnalyzeInstalledApks("com.example.other")
            ),
            r.actions
        )
    }

    @Test
    fun `anything outside the allowlist or the owned targets is rejected`() {
        val notOwned = start.replace("com.example.debugapp", "com.victim.app")
        val shell = """{"type":"run_shell","package":"com.example.debugapp","command":"id"}"""
        val injected = start.replace("com.example.debugapp", "com.example.debugapp; reboot")
        val extraKey = start.replace("}", ",\"command\":\"id\"}")
        val missingFlag = """{"type":"start_recording","package":"com.example.debugapp","ui":true}"""
        val stringFlag = start.replace("\"ui\":true", "\"ui\":\"true\"")
        val r = ActionProposals.parse(doc(notOwned, shell, injected), owned)
        assertTrue(r.actions.isEmpty())
        assertEquals(3, r.rejected)
        val r2 = ActionProposals.parse(doc(extraKey, missingFlag, stringFlag), owned)
        assertTrue(r2.actions.isEmpty())
        assertEquals(3, r2.rejected)
    }

    @Test
    fun `the number of proposals is bounded and duplicates collapse`() {
        val r = ActionProposals.parse(doc(start, start, analyze, analyze, start), owned)
        // Only the first three items are read: start, start (duplicate), analyze. Two more are over the limit.
        assertEquals(2, r.actions.size)
        assertEquals(3, r.rejected)
    }

    @Test
    fun `output that is not the expected document yields nothing`() {
        listOf("", "run rm -rf /", "[]", """{"actions":"x"}""", """{"actions":[],"extra":1}""", """{"action":[]}""").forEach {
            val r = ActionProposals.parse(it, owned)
            assertTrue("'$it'", r.actions.isEmpty())
        }
    }

    @Test
    fun `an approval is one-shot and returns exactly the proposed action`() {
        val approvals = ActionApprovals()
        val action = ApprovedAction.StartRecording("com.example.debugapp", true, false)
        val p = approvals.propose(action)
        assertEquals(1, approvals.pendingCount())
        assertEquals(action, approvals.approve(p.id, action.fingerprint()))
        assertNull("replay must fail", approvals.approve(p.id, action.fingerprint()))
        assertEquals(0, approvals.pendingCount())
    }

    @Test
    fun `an approval for different parameters is refused and discards the proposal`() {
        val approvals = ActionApprovals()
        val shown = ApprovedAction.StartRecording("com.example.debugapp", captureUi = false, captureLogcat = false)
        val p = approvals.propose(ApprovedAction.StartRecording("com.example.debugapp", captureUi = true, captureLogcat = true))
        assertNull(approvals.approve(p.id, shown.fingerprint()))
        assertNull("the proposal is gone", approvals.approve(p.id, p.action.fingerprint()))
    }

    @Test
    fun `an expired or unknown proposal cannot be approved`() {
        var now = 1_000L
        val approvals = ActionApprovals(clock = { now }, ttlMillis = 100)
        val action = ApprovedAction.AnalyzeInstalledApks("com.example.other")
        val p = approvals.propose(action)
        now += 100
        assertNull(approvals.approve(p.id, action.fingerprint()))
        assertNull(approvals.approve("not-a-proposal", action.fingerprint()))
    }

    @Test
    fun `a rejected proposal is gone`() {
        val approvals = ActionApprovals()
        val action = ApprovedAction.AnalyzeInstalledApks("com.example.other")
        val p = approvals.propose(action)
        approvals.reject(p.id)
        assertNull(approvals.approve(p.id, action.fingerprint()))
    }

    @Test
    fun `pending proposals are bounded, oldest first out`() {
        val approvals = ActionApprovals()
        val first = approvals.propose(ApprovedAction.AnalyzeInstalledApks("com.example.a"))
        repeat(ActionApprovals.MAX_PENDING) { approvals.propose(ApprovedAction.AnalyzeInstalledApks("com.example.b$it")) }
        assertEquals(ActionApprovals.MAX_PENDING, approvals.pendingCount())
        assertNull(approvals.approve(first.id, first.action.fingerprint()))
    }

    @Test
    fun `fingerprints are deterministic and distinguish every field`() {
        val a = ApprovedAction.StartRecording("com.example.debugapp", true, false)
        assertEquals(a.fingerprint(), a.copy().fingerprint())
        assertNotEquals(a.fingerprint(), a.copy(captureUi = false).fingerprint())
        assertNotEquals(a.fingerprint(), a.copy(captureLogcat = true).fingerprint())
        assertNotEquals(a.fingerprint(), a.copy(packageName = "com.example.other").fingerprint())
        assertNotEquals(a.fingerprint(), ApprovedAction.AnalyzeInstalledApks("com.example.debugapp").fingerprint())
    }

    @Test
    fun `patch workspace proposals bind the exact package and supported capability`() {
        val action = ApprovedAction.OpenPatchWorkspace("com.example.debugapp", "manifest.identity", "Application label and version")
        val approvals = ActionApprovals()
        val pending = approvals.propose(action)
        assertEquals(action, approvals.approve(pending.id, action.fingerprint()))
        assertNull(approvals.approve(pending.id, action.fingerprint()))
        assertTrue(action.describe().contains("com.example.debugapp"))
        assertTrue(action.describe().contains("Application label and version"))
        assertTrue(action.describe().contains("inspect the installed APK set"))
        assertTrue(action.describe().contains("requires root"))
        assertTrue(action.describe().contains("no patch is applied"))
        assertNotEquals(action.fingerprint(), action.copy(capabilityId = "manifest.flags").fingerprint())
        assertNotEquals(action.fingerprint(), action.copy(packageName = "com.example.other").fingerprint())
    }

    @Test
    fun `the description names the package and each option`() {
        val d = ApprovedAction.StartRecording("com.example.debugapp", true, true).describe()
        assertTrue(d.contains("com.example.debugapp") && d.contains("UI events") && d.contains("log lines"))
        assertTrue(ApprovedAction.AnalyzeInstalledApks("com.example.other").describe().contains("com.example.other"))
    }
}
