package com.azzahid.jezail

import com.azzahid.jezail.ui.app.AssistantEvidenceText
import com.azzahid.jezail.ui.app.AssistantFacts
import com.azzahid.jezail.ui.app.AssistantFailureText
import com.azzahid.jezail.ui.app.AssistantRequestKind
import com.azzahid.jezail.ui.app.AssistantUiMapper
import com.azzahid.jezail.ui.app.FindingFacts
import com.azzahid.jezail.ui.app.FindingsFacts
import com.azzahid.jezail.ui.app.ModelFacts
import com.azzahid.jezail.ui.app.ProposalFacts
import com.azzahid.jezail.ui.model.ActionProposalUi
import com.azzahid.jezail.ui.model.AssistantUiState
import com.azzahid.jezail.ui.model.EvidenceUi
import com.azzahid.jezail.ui.model.FindingUi
import com.azzahid.jezail.ui.model.ModelSource
import com.azzahid.jezail.ui.model.ModelUi
import com.azzahid.jezail.ui.model.TokenRequirement
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** The assistant's session becomes the stateless Assistant screen's state, and each failure is put into words. */
class AssistantUiMapperTest {

    private val mib = 1024L * 1024

    private fun local(size: Long? = 1_000L * mib, ram: Long? = 3072, license: String? = "Apache-2.0 · LiquidAI") = ModelFacts(
        name = "LFM3-1.7B Uncensored", version = "1.2", onDevice = true, license = license, sizeBytes = size, minRamMiB = ram,
        operator = null, promptHandling = "on-device", terms = null, needsUrl = false, auth = "none",
    )

    private fun endpoint(
        operator: String? = "Acme AI", handling: String = "not-retained", terms: String? = "https://acme.example/terms",
        needsUrl: Boolean = true, auth: String = "optional-bearer",
    ) = ModelFacts(
        name = "LFM3-1.7B Uncensored", version = "2.0", onDevice = false, license = null, sizeBytes = null, minRamMiB = null,
        operator = operator, promptHandling = handling, terms = terms, needsUrl = needsUrl, auth = auth,
    )

    private fun facts(
        model: ModelFacts? = null,
        installing: Boolean = false,
        weightsReady: Boolean = false,
        canAttach: Boolean = false,
        preview: String? = null,
        busy: Boolean = false,
        reply: String? = null,
        request: AssistantRequestKind = AssistantRequestKind.Prompt,
        findings: FindingsFacts? = null,
        proposals: List<ProposalFacts> = emptyList(),
        suggested: Int = proposals.size,
        rejectedActions: Int = 0,
        actionResult: String? = null,
        error: String? = null,
    ) = AssistantFacts(
        model, installing, weightsReady, canAttach, preview, busy, reply, request, findings, proposals, suggested, rejectedActions, actionResult, error,
    )

    private fun map(f: AssistantFacts, now: Long = 0L) = AssistantUiMapper.map(f, now)


    @Test
    fun `agent activity summaries reach the screen state`() {
        val steps = listOf("Calling: installed APK metadata.", "Result: Inspected com.example.app.")
        val ui = map(facts().copy(agentStatus = "Thinking (step 2 of 5)", agentSteps = steps))
        assertEquals(steps, ui.agentSteps)
        assertEquals("Thinking (step 2 of 5)", ui.agentStatus)
    }

    @Test
    fun `agent activity summaries reach the screen state`() {
        val steps = listOf("Calling: installed APK metadata.", "Result: Inspected com.example.app.")
        val ui = map(facts().copy(agentStatus = "Thinking (step 2 of 5)", agentSteps = steps))
        assertEquals(steps, ui.agentSteps)
        assertEquals("Thinking (step 2 of 5)", ui.agentStatus)
    }

    // --- the model

    @Test
    fun `nothing chosen gives an empty screen`() {
        assertEquals(AssistantUiState(null, false, false, null, false, null, emptyList(), emptyList(), null, null), map(facts()))
    }

    @Test
    fun `an on-device model shows its download size and RAM, rounded up, and whether the weights are ready`() {
        val m = map(facts(model = local(size = 1_000L * mib + 1), weightsReady = false)).model!!
        assertEquals("LFM3-1.7B Uncensored", m.name)
        assertEquals("1.2", m.version)
        assertEquals(ModelSource.OnDevice, m.source)
        assertEquals(1001L, m.downloadMiB)
        assertEquals(3072L, m.minRamMiB)
        assertFalse(m.weightsReady)
        assertEquals("Apache-2.0 · LiquidAI", m.license)
        assertNull(m.dataPolicy)
        assertFalse(m.needsUrl)
        assertEquals(TokenRequirement.None, m.token)
        assertTrue(map(facts(model = local(), weightsReady = true)).model!!.weightsReady)
    }

    @Test
    fun `a size or RAM the package does not declare stays unknown, and so does a missing licence`() {
        val m = map(facts(model = local(size = null, ram = null, license = null))).model!!
        assertNull(m.downloadMiB)
        assertNull(m.minRamMiB)
        assertEquals("Not declared by the package", m.license)
        assertEquals("Not declared by the package", map(facts(model = local(license = "  "))).model!!.license)
    }

    @Test
    fun `an exact number of MiB is not rounded up`() {
        assertEquals(1000L, map(facts(model = local(size = 1000L * mib))).model!!.downloadMiB)
    }

    @Test
    fun `an endpoint model shows its data policy, whether it needs an address and what token it takes`() {
        val m = map(facts(model = endpoint(), weightsReady = true)).model!!
        assertEquals(ModelSource.Endpoint, m.source)
        assertNull(m.downloadMiB)
        assertNull(m.minRamMiB)
        assertFalse(m.weightsReady)
        assertEquals("Set by the provider", m.license)
        assertEquals("Run by Acme AI. Prompts are not retained. Terms: https://acme.example/terms", m.dataPolicy)
        assertTrue(m.needsUrl)
        assertEquals(TokenRequirement.Optional, m.token)
        assertEquals(TokenRequirement.Required, map(facts(model = endpoint(auth = "required-bearer"))).model!!.token)
        assertEquals(TokenRequirement.None, map(facts(model = endpoint(auth = "none"))).model!!.token)
        assertFalse(map(facts(model = endpoint(needsUrl = false))).model!!.needsUrl)
    }

    @Test
    fun `each way the provider handles prompts is said in words`() {
        fun policy(handling: String, operator: String? = "P", terms: String? = null) =
            AssistantUiMapper.dataPolicy(endpoint(operator = operator, handling = handling, terms = terms))
        assertEquals("Run by P. Prompts are not retained.", policy("not-retained"))
        assertEquals("Run by P. Prompts are logged by the provider.", policy("logged"))
        assertEquals("Run by P. Prompts may be used to train models.", policy("may-train"))
        assertEquals("Run by P. The provider does not say how prompts are handled.", policy("unknown"))
        assertEquals("The package does not name who runs it. Prompts are logged by the provider.", policy("logged", operator = null))
    }

    // --- busy, installing, evidence

    @Test
    fun `installing makes only the download look busy`() {
        val installing = map(facts(model = local(), busy = true, installing = true))
        assertTrue(installing.installing)
        assertFalse(installing.busy)
        val sending = map(facts(model = local(), busy = true, weightsReady = true))
        assertFalse(sending.installing)
        assertTrue(sending.busy)
        assertFalse(map(facts(model = local())).busy)
    }

    @Test
    fun `evidence can be attached only when an export exists and is shown once attached`() {
        assertTrue(map(facts(canAttach = true)).canAttachEvidence)
        assertFalse(map(facts()).canAttachEvidence)
        assertNull(map(facts(canAttach = true)).evidence)
        val preview = """{"summary":{"available":true,"packageName":"com.example.app"},"evidence":[{"section":"logcat","index":3,"row":{}}],"note":"n"}"""
        val e = map(facts(preview = preview)).evidence!!
        assertTrue(e.attached)
        assertTrue(e.preview, e.preview.startsWith("Exported recording of com.example.app and 1 evidence row (Log lines 1)"))
    }

    @Test
    fun `the evidence preview says how much goes with the prompt and stays short`() {
        val rows = (1..20).joinToString(",") { """{"section":"${if (it % 3 == 0) "bookmarks" else if (it % 2 == 0) "logcat" else "process_samples"}","index":$it,"row":{"a":"b"}}""" }
        val preview = """{"summary":{"packageName":"com.example.app"},"evidence":[$rows],"note":"n"}"""
        val text = AssistantEvidenceText.previewSummary(preview)
        assertTrue(text, text.startsWith("Exported recording of com.example.app and 20 evidence rows (Log lines 7, Process samples 7, Bookmarks 6)"))
        assertTrue(text, text.contains("${preview.length} characters go with the prompt"))
        assertTrue(text.length <= 240)
    }

    @Test
    fun `a summary with no rows, no package or an odd shape is still described`() {
        val bare = """{"summary":{"a":1},"evidence":[]}"""
        assertEquals("Exported recording (summary only); ${bare.length} characters go with the prompt.", AssistantEvidenceText.previewSummary(bare))
        assertEquals("not json at all", AssistantEvidenceText.previewSummary("not json at all"))
        assertEquals(240, AssistantEvidenceText.previewSummary("z".repeat(1000)).length)
        val many = (1..8).joinToString(",") { """{"section":"s$it","index":0,"row":1}""" }
        val text = AssistantEvidenceText.previewSummary("""{"summary":{},"evidence":[$many]}""")
        assertTrue(text, text.contains("and 5 more kinds"))
    }

    // --- findings

    private fun log(vararg fields: Pair<String, String>) = Json.parseToJsonElement("{" + fields.joinToString(",") { "\"${it.first}\":${it.second}" } + "}")

    @Test
    fun `a finding's evidence reads as section, index and the values of the row`() {
        val row = log("elapsedMillis" to "1200", "priority" to "\"E\"", "pid" to "42", "tag" to "\"NetClient\"", "message" to "\"boom\\nsecond   line\"")
        val lines = AssistantEvidenceText.lines("logcat", 3, row)
        assertEquals(
            listOf("Log lines (logcat[3])", "Elapsed millis: 1200", "Priority: E", "Pid: 42", "Tag: NetClient", "Message: boom second line"),
            lines,
        )
        assertTrue(lines.none { it.contains("{") || it.contains("\"") })
    }

    @Test
    fun `nulls are skipped, nested values summarised, long values cut, and fields beyond eight counted`() {
        val row = log(
            "a" to "null", "nestedObject" to """{"x":1,"y":"two","deep":{"z":1}}""", "list" to "[1,2,3]", "bigList" to "[1,2,3,4,5,6]",
            "objectOnly" to """{"deep":{"z":1}}""", "long" to "\"${"w".repeat(400)}\"", "f1" to "1", "f2" to "2", "f3" to "3", "f4" to "4", "f5" to "5",
        )
        val lines = AssistantEvidenceText.lines("timeline", 0, row)
        assertEquals("Timeline (timeline[0])", lines[0])
        assertTrue(lines.none { it.startsWith("A:") })
        assertTrue(lines.contains("Nested object: x=1, y=two"))
        assertTrue(lines.contains("List: 1, 2, 3"))
        assertTrue(lines.contains("Big list: 6 items"))
        assertTrue(lines.contains("Object only: 1 fields"))
        val long = lines.single { it.startsWith("Long: ") }
        assertEquals("Long: ".length + 160, long.length)
        assertTrue(long.endsWith("…"))
        assertEquals(1 + 8 + 1, lines.size)
        assertEquals("and 2 more fields", lines.last())
    }

    @Test
    fun `rows that are not objects, and sections the table does not know, are still readable`() {
        assertEquals(listOf("Future thing (future_thing[2])", "7 items"), AssistantEvidenceText.lines("future_thing", 2, Json.parseToJsonElement("[1,2,3,4,5,6,7]")))
        assertEquals(listOf("Bookmarks (bookmarks[0])", "hello"), AssistantEvidenceText.lines("bookmarks", 0, Json.parseToJsonElement("\"hello\"")))
        assertEquals(listOf("Bookmarks (bookmarks[0])", "The row is empty."), AssistantEvidenceText.lines("bookmarks", 0, Json.parseToJsonElement("null")))
        assertEquals(listOf("Bookmarks (bookmarks[0])", "The row has no values."), AssistantEvidenceText.lines("bookmarks", 0, Json.parseToJsonElement("{}")))
    }

    @Test
    fun `every section the report serves has a title`() {
        val sections = listOf(
            "process_samples", "ui_events", "trace_events", "static_symbols", "dex_files", "native_libraries", "skipped_entries",
            "mapping_candidates", "baseline_entries", "baseline_security", "candidate_entries", "candidate_security", "build_changes",
            "build_security_changes", "profile_stacks", "profile_hotspots", "site_profiles", "call_edges", "behavior_groups",
            "ui_associations", "native_matches", "timeline", "timeline_unaligned", "apk_artifacts", "logcat", "correlation_groups",
            "bookmarks", "dex_classes", "native_needs", "dex_methods", "dex_calls", "comparison_metrics", "comparison_coverage",
            "comparison_sites", "comparison_hotspots",
        )
        sections.forEach { assertFalse(it, AssistantEvidenceText.title(it).contains('_')) }
        assertEquals(sections.size, sections.map { AssistantEvidenceText.title(it) }.toSet().size)
    }

    @Test
    fun `findings carry their confidence, claim, limitation and formatted evidence`() {
        val f = FindingFacts("The client gave up", "logcat", 3, "high", "Only one log line", log("priority" to "\"E\"", "message" to "\"timeout\""))
        val ui = map(facts(findings = FindingsFacts(listOf(f), 0), reply = "{}", request = AssistantRequestKind.Findings)).findings
        assertEquals(
            listOf(FindingUi("high confidence", "The client gave up", listOf("Log lines (logcat[3])", "Priority: E", "Message: timeout"), "Only one log line")),
            ui,
        )
    }

    // --- the reply

    @Test
    fun `a prompt's reply is shown as the model wrote it`() {
        assertEquals("Hello", map(facts(reply = "Hello")).reply)
        assertNull(map(facts()).reply)
    }

    @Test
    fun `findings are introduced in words and the model's JSON is not shown when they are usable`() {
        val f = FindingFacts("c", "logcat", 0, "low", "l", log("a" to "1"))
        val text = map(facts(reply = "{raw json}", request = AssistantRequestKind.Findings, findings = FindingsFacts(listOf(f), 2))).reply!!
        assertTrue(text, text.startsWith("Findings below: 1. Each cites a row of your exported recording"))
        assertTrue(text, text.endsWith("Dropped: 2 (unknown rows, a missing limitation or malformed)."))
        assertFalse(text.contains("raw json"))
    }

    @Test
    fun `when no finding is usable the model's own reply is kept so it can still be read`() {
        val text = map(facts(reply = "I could not tell", request = AssistantRequestKind.Findings, findings = FindingsFacts(emptyList(), 1))).reply!!
        assertEquals("The reply contained no usable findings. Dropped: 1 (unknown rows, a missing limitation or malformed).\n\nModel reply:\nI could not tell", text)
        val noParse = map(facts(reply = "plain", request = AssistantRequestKind.Findings, findings = null)).reply!!
        assertEquals("The reply contained no usable findings.\n\nModel reply:\nplain", noParse)
    }

    @Test
    fun `suggested actions are introduced in words, and an empty suggestion keeps the reply`() {
        val p = ProposalFacts("1", "Start a recording of com.x", 10_000)
        val some = map(facts(reply = "{}", request = AssistantRequestKind.Actions, proposals = listOf(p), rejectedActions = 1)).reply!!
        assertEquals(
            "Actions suggested: 1. Nothing runs unless you approve it. Dropped: 1 (not allowed, not a debuggable app on this device, or malformed).",
            some,
        )
        val none = map(facts(reply = "sorry", request = AssistantRequestKind.Actions)).reply!!
        assertEquals("The reply suggested no action you can approve.\n\nModel reply:\nsorry", none)
    }

    @Test
    fun `the intro stays true after the suggestions expire or are decided`() {
        val text = map(facts(reply = "{}", request = AssistantRequestKind.Actions, proposals = emptyList(), suggested = 2)).reply!!
        assertTrue(text, text.startsWith("Actions suggested: 2."))
    }

    @Test
    fun `an action result and an error pass through`() {
        val ui = map(facts(actionResult = "Requested a recording of com.x", error = "Local inference failed."))
        assertEquals("Requested a recording of com.x", ui.actionResult)
        assertEquals("Local inference failed.", ui.error)
    }

    // --- the countdown

    private val now = 1_000_000L

    @Test
    fun `a suggestion shows the whole two-minute window when it is new`() {
        val ui = map(facts(proposals = listOf(ProposalFacts("a", "Do it", now + 120_000))), now).proposals
        assertEquals(listOf(ActionProposalUi("a", "Do it", 120, 120)), ui)
        assertEquals(120, AssistantUiMapper.PROPOSAL_WINDOW_SECONDS)
    }

    @Test
    fun `the seconds left count down once a second and round up, so the last second reads one`() {
        fun seconds(left: Long) = map(facts(proposals = listOf(ProposalFacts("a", "d", now + left))), now).proposals.single().secondsLeft
        assertEquals(120, seconds(119_001))
        assertEquals(119, seconds(119_000))
        assertEquals(60, seconds(59_001))
        assertEquals(2, seconds(1_001))
        assertEquals(1, seconds(1_000))
        assertEquals(1, seconds(1))
    }

    @Test
    fun `ticking the clock walks one suggestion down and removes it at the end`() {
        val p = ProposalFacts("a", "d", now + 3_000)
        val readings = (0..3).map { t -> map(facts(proposals = listOf(p)), now + t * 1_000L).proposals.singleOrNull()?.secondsLeft }
        assertEquals(listOf(3, 2, 1, null), readings)
    }

    @Test
    fun `an expired suggestion cannot be approved, so it is not offered`() {
        assertEquals(emptyList<ActionProposalUi>(), map(facts(proposals = listOf(ProposalFacts("a", "d", now))), now).proposals)
        assertEquals(emptyList<ActionProposalUi>(), map(facts(proposals = listOf(ProposalFacts("a", "d", now - 5_000))), now).proposals)
    }

    @Test
    fun `a window longer than the policy is not shown as longer, and each suggestion keeps its own time`() {
        val ps = listOf(ProposalFacts("a", "first", now + 500_000), ProposalFacts("b", "second", now + 30_000))
        val ui = map(facts(proposals = ps), now).proposals
        assertEquals(listOf("a", "b"), ui.map { it.id })
        assertEquals(listOf(120, 30), ui.map { it.secondsLeft })
        assertTrue(ui.all { it.totalSeconds == 120 })
    }

    // --- failures

    @Test
    fun `an install that is short of RAM or storage says which, with the numbers`() {
        assertEquals(
            "This device does not have enough RAM for this model (it needs at least 3072 MiB). Nothing was downloaded.",
            AssistantFailureText.install(IllegalArgumentException("Insufficient device RAM"), 1000, 3072),
        )
        assertEquals(
            "This device does not have enough RAM for this model. Nothing was downloaded.",
            AssistantFailureText.install(IllegalArgumentException("Insufficient device RAM"), 1000, null),
        )
        val storage = "There is not enough free storage for the download (about 1000 MiB). Free some space and try again."
        assertEquals(storage, AssistantFailureText.install(IllegalArgumentException("Insufficient storage"), 1000, 3072))
        assertEquals(storage, AssistantFailureText.install(IOException("write failed: ENOSPC (No space left on device)"), 1000, 3072))
        assertEquals(
            "There is not enough free storage for the download. Free some space and try again.",
            AssistantFailureText.install(IllegalArgumentException("Insufficient storage"), null, null),
        )
    }

    @Test
    fun `an install that fails on the network says so`() {
        listOf(UnknownHostException("host"), SocketTimeoutException("timeout"), SSLHandshakeException("handshake"), FileNotFoundException("gone"), IOException())
            .forEach {
                val text = AssistantFailureText.install(it, 1000, 3072)
                assertTrue("${it::class.simpleName}: $text", text.startsWith("The download failed: the model server could not be reached"))
            }
    }

    @Test
    fun `an install that downloads the wrong bytes says it was checked and discarded`() {
        val text = AssistantFailureText.install(IllegalArgumentException("Failed requirement."), 1000, 3072)
        assertTrue(text, text.contains("did not match the signed size and checksum"))
        assertTrue(text.contains("discarded"))
        assertEquals(
            "The downloaded file is not a valid model file. It was deleted.",
            AssistantFailureText.install(IllegalStateException("Invalid GGUF"), 1000, 3072),
        )
    }

    @Test
    fun `an unrecognised install failure keeps the general advice`() {
        assertEquals(
            "Local model installation failed: check storage, network and signed checksum.",
            AssistantFailureText.install(IllegalStateException("odd"), 1000, 3072),
        )
    }

    @Test
    fun `local inference failures name the cause where the exception does`() {
        fun local(e: Throwable) = AssistantFailureText.send(e, local = true)
        assertEquals("This device does not have enough RAM to run the model.", local(IllegalArgumentException("Insufficient device RAM")))
        assertEquals("Local inference did not finish within 5 minutes and was stopped.", local(IllegalStateException("Local inference timed out")))
        assertEquals(
            "The device is too hot to run a local model now. Let it cool down and try again.",
            local(IllegalStateException("The device is too hot to run a local model now. Let it cool down and try again.")),
        )
        assertEquals("Install the verified model weights first.", local(IllegalStateException("Install verified weights first")))
        assertTrue(local(IllegalStateException("Local inference is not available on this ABI")).startsWith("On-device inference is not available"))
        assertEquals("Local inference failed. Check model compatibility, context size and device memory.", local(RuntimeException("jni")))
    }

    @Test
    fun `endpoint failures name the cause where the exception does`() {
        fun remote(e: Throwable) = AssistantFailureText.send(e, local = false)
        assertEquals("The endpoint rejected the request. Check the address and the access token.", remote(IllegalArgumentException("Model endpoint rejected request")))
        assertEquals("Could not reach the endpoint. Check the network and the address.", remote(UnknownHostException("h")))
        assertTrue(remote(IllegalArgumentException("No bounded text reply")).startsWith("The endpoint's reply was empty"))
        assertTrue(remote(IllegalArgumentException("Model reply exceeds limit")).startsWith("The endpoint's reply was empty"))
        assertEquals("Model request failed. Check the selected endpoint and credentials.", remote(RuntimeException("x")))
    }

    @Test
    fun `a rejected package gives the reader's reason, or the general advice`() {
        val tail = "Select a signed LFM3-1.7B Uncensored model asset or direct-chat package; paid and sandbox-only packages are not supported."
        assertEquals(
            "Package rejected: Model package is not signed by the pinned Azphalt store key. $tail",
            AssistantFailureText.acquire(IllegalArgumentException("Model package is not signed by the pinned Azphalt store key")),
        )
        assertEquals("Package rejected or unsupported. $tail", AssistantFailureText.acquire(IllegalArgumentException("Failed requirement.")))
        assertEquals("Package rejected or unsupported. $tail", AssistantFailureText.acquire(IOException("disk")))
        assertEquals("Package rejected or unsupported. $tail", AssistantFailureText.acquire(IllegalArgumentException("x".repeat(500))))
    }

    @Test
    fun `evidence that cannot be attached says why`() {
        assertEquals(AssistantFailureText.NO_EVIDENCE, AssistantFailureText.preview(IllegalStateException("Export a stopped diagnostic report first")))
        assertTrue(AssistantFailureText.preview(IllegalArgumentException("Summary too large")).contains("too large"))
    }

    @Test
    fun `the missing store message says Azphalt Store is not installed`() {
        assertTrue(AssistantFailureText.STORE_MISSING.startsWith("Azphalt Store is not installed"))
    }

    // --- secrets

    @Test
    fun `no state type holds an address, token, key or prompt`() {
        val forbidden = Regex("url|uri|token|key|secret|credential|password|passphrase|prompt|endpoint", RegexOption.IGNORE_CASE)
        listOf(
            AssistantFacts::class.java, AssistantUiState::class.java, ModelUi::class.java, EvidenceUi::class.java, FindingUi::class.java,
            ActionProposalUi::class.java, ProposalFacts::class.java, FindingFacts::class.java, FindingsFacts::class.java,
        ).forEach { type ->
            type.declaredFields.forEach { f ->
                // The two allowed fields only say whether an address or a token is wanted; neither can hold one.
                if (type == ModelUi::class.java && f.name == "token") assertEquals(TokenRequirement::class.java, f.type)
                else if (type == ModelUi::class.java && f.name == "needsUrl") assertEquals(Boolean::class.javaPrimitiveType, f.type)
                else assertFalse("${type.simpleName}.${f.name}", forbidden.containsMatchIn(f.name))
            }
        }
        assertNotNull(ModelUi::class.java.getDeclaredField("token"))
    }

    @Test
    fun `an endpoint package's facts hold its policy, never an address`() {
        val fields = ModelFacts::class.java.declaredFields.map { it.name }
        assertTrue("needsUrl" in fields)
        assertFalse((fields - "needsUrl").any { it.contains("url", ignoreCase = true) || it.contains("uri", ignoreCase = true) })
    }
}
