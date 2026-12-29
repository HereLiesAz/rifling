package com.azzahid.jezail

import com.azzahid.jezail.core.data.DiagnosticArchiveStore
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P1.5: completed sessions are kept with a fingerprint, bounded retention and explicit deletion. */
class DiagnosticArchiveStoreTest {

    private lateinit var dir: File
    private var now = 1_000L
    private lateinit var store: DiagnosticArchiveStore

    @Before
    fun setup() {
        dir = Files.createTempDirectory("archive").toFile()
        store = DiagnosticArchiveStore(dir) { now }
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private fun id(n: Int) = "00000000-0000-0000-0000-%012d".format(n)

    private fun session(n: Int, pkg: String = "example.app", stopped: Boolean = true) = DiagnosticSession(
        pkg, 100L + n, samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING)),
        stopped = stopped, sessionId = id(n)
    )

    @Test
    fun `a session round-trips and is listed with its digest and size`() {
        val s = session(1)
        val entry = store.save(s)
        assertEquals(id(1), entry.sessionId)
        assertEquals("example.app", entry.packageName)
        assertEquals(64, entry.sha256.length)
        assertTrue(entry.sizeBytes > 0)
        assertEquals(listOf(entry), store.list())
        assertEquals(s, store.load(id(1)))
    }

    @Test
    fun `archive distinguishes stopped local sessions from explicitly exported reports`() {
        val local = store.save(session(1), exported = false)
        assertEquals(false, local.exported)
        assertEquals(false, store.list().single().exported)
        val exported = store.save(session(1), exported = true)
        assertEquals(true, exported.exported)
        assertEquals(true, store.list().single().exported)
    }

    @Test
    fun `legacy archive indexes without export metadata remain visible as exported`() {
        store.save(session(1))
        val index = File(dir, "index.json")
        index.writeText(index.readText().replace("," + '"' + "exported" + '"' + ":true", ""))
        assertEquals(null, store.list().single().exported)
    }

    @Test
    fun `only completed, identified sessions are archived`() {
        assertThrows(IllegalArgumentException::class.java) { store.save(session(1, stopped = false)) }
        assertThrows(IllegalArgumentException::class.java) { store.save(session(1).copy(sessionId = null)) }
        assertThrows(IllegalArgumentException::class.java) { store.save(session(1).copy(sessionId = "../../evil")) }
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `identifiers that are not canonical uuids never reach the file system`() {
        listOf("../x", "a/b", "", "not-a-uuid", id(1) + "/..").forEach {
            assertThrows("load $it", IllegalArgumentException::class.java) { store.load(it) }
            assertThrows("delete $it", IllegalArgumentException::class.java) { store.delete(it) }
        }
    }

    @Test
    fun `saving the same session again replaces it`() {
        store.save(session(1))
        now += 10
        store.save(session(1).copy(interrupted = true, stopped = true))
        assertEquals(1, store.list().size)
        assertTrue(store.load(id(1)).interrupted)
    }

    @Test
    fun `altered bytes fail the integrity check instead of loading`() {
        store.save(session(1))
        val file = File(dir, id(1) + ".json")
        file.writeText(file.readText().replace("example.app", "example.evl"))
        val error = assertThrows(IllegalStateException::class.java) { store.load(id(1)) }
        assertTrue(error.message, error.message!!.contains("integrity"))
    }

    @Test
    fun `a missing file and an unknown id are reported`() {
        store.save(session(1))
        File(dir, id(1) + ".json").delete()
        assertThrows(IllegalStateException::class.java) { store.load(id(1)) }
        assertThrows(IllegalStateException::class.java) { store.load(id(9)) }
    }

    @Test
    fun `delete removes the file and the index entry once`() {
        store.save(session(1))
        assertTrue(store.delete(id(1)))
        assertFalse(File(dir, id(1) + ".json").exists())
        assertTrue(store.list().isEmpty())
        assertFalse(store.delete(id(1)))
    }

    @Test
    fun `list is newest first`() {
        store.save(session(1)); now += 5
        store.save(session(2)); now += 5
        store.save(session(3))
        assertEquals(listOf(id(3), id(2), id(1)), store.list().map { it.sessionId })
    }

    @Test
    fun `retention keeps the newest by count`() {
        for (n in 1..5) { store.save(session(n)); now += 10 }
        val deleted = store.enforceRetention(maxCount = 2)
        assertEquals(setOf(id(1), id(2), id(3)), deleted.toSet())
        assertEquals(listOf(id(5), id(4)), store.list().map { it.sessionId })
        assertFalse(File(dir, id(1) + ".json").exists())
    }

    @Test
    fun `retention drops sessions older than the age limit`() {
        store.save(session(1)); now += 1_000
        store.save(session(2)); now += 1_000
        store.save(session(3)); now += 100
        val deleted = store.enforceRetention(maxCount = 10, maxAgeMillis = 1_500)
        assertEquals(listOf(id(1)), deleted)
        assertEquals(setOf(id(2), id(3)), store.list().map { it.sessionId }.toSet())
    }

    @Test
    fun `aggregate quota removes oldest sessions until stored bytes fit`() {
        store.save(session(1)); now += 10
        store.save(session(2)); now += 10
        store.save(session(3))
        val deleted = store.enforceRetention(maxCount = 10, maxTotalBytes = 1)
        assertEquals(setOf(id(1), id(2), id(3)), deleted.toSet())
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `index recovery preserves local-only MCP visibility from the session payload`() {
        store.save(session(1), exported = false)
        File(dir, "index.json").writeText("{ broken")
        assertEquals(false, store.list().single().exported)
    }

    @Test
    fun `a corrupt index is preserved and rebuilt from the session files`() {
        store.save(session(1)); store.save(session(2))
        File(dir, "index.json").writeText("{ this is not json")
        val rebuilt = store.list()
        assertEquals(setOf(id(1), id(2)), rebuilt.map { it.sessionId }.toSet())
        assertTrue(File(dir, "index.json.corrupt").isFile)
        assertEquals(session(2), store.load(id(2)))
    }

    @Test
    fun `an unrelated file in the directory is ignored`() {
        store.save(session(1))
        File(dir, "notes.json").writeText("{}")
        File(dir, "random.txt").writeText("x")
        File(dir, "index.json").delete()
        assertEquals(listOf(id(1)), store.list().map { it.sessionId })
    }
}
