package com.azzahid.jezail

import com.azzahid.jezail.core.data.DeveloperProject
import com.azzahid.jezail.core.data.DeveloperProjectStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P3.4-P3.6: developer-owned projects persist beyond one session, with an integrity-checked index. */
class DeveloperProjectStoreTest {

    private lateinit var dir: File
    private var now = 1_000L
    private lateinit var store: DeveloperProjectStore

    @Before
    fun setup() {
        dir = Files.createTempDirectory("projects").toFile()
        store = DeveloperProjectStore(dir) { now }
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private fun id(n: Int) = "00000000-0000-0000-0000-%012d".format(n)

    private fun project(n: Int, name: String = "my-app") = DeveloperProject(
        id = id(n), name = name, createdAtEpochMillis = 100L + n, updatedAtEpochMillis = 100L + n,
        originalArtifactName = "app.apk", originalArtifactSha256 = "a".repeat(64), patchSetText = "{}",
    )

    @Test
    fun `a project round-trips and is listed with its digest and size`() {
        val p = project(1)
        val entry = store.save(p)
        assertEquals(id(1), entry.id)
        assertEquals("my-app", entry.name)
        assertEquals("app.apk", entry.originalArtifactName)
        assertEquals(64, entry.sha256.length)
        assertTrue(entry.sizeBytes > 0)
        assertEquals(listOf(entry), store.list())
        assertEquals(p, store.load(id(1)))
    }

    @Test
    fun `only a canonical id and a non-blank, bounded name are accepted`() {
        assertThrows(IllegalArgumentException::class.java) { store.save(project(1).copy(id = "../../evil")) }
        assertThrows(IllegalArgumentException::class.java) { store.save(project(1).copy(name = "")) }
        assertThrows(IllegalArgumentException::class.java) { store.save(project(1).copy(name = "x".repeat(101))) }
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `saving again under the same id updates it in place and keeps the original creation time`() {
        store.save(project(1))
        now = 2_000L
        val updated = store.save(project(1, name = "renamed").copy(createdAtEpochMillis = 999L))
        assertEquals(1, store.list().size)
        assertEquals("renamed", updated.name)
        assertEquals(100L + 1, updated.createdAtEpochMillis)
        assertEquals(2_000L, updated.updatedAtEpochMillis)
        assertEquals("renamed", store.load(id(1)).name)
    }

    @Test
    fun `deleting removes it from the index and reports whether it existed`() {
        store.save(project(1))
        assertTrue(store.delete(id(1)))
        assertTrue(store.list().isEmpty())
        assertEquals(false, store.delete(id(1)))
    }

    @Test
    fun `tampered bytes fail the integrity check on load`() {
        store.save(project(1))
        File(dir, "${id(1)}.json").writeText("{\"tampered\":true}")
        assertThrows(IllegalStateException::class.java) { store.load(id(1)) }
    }

    @Test
    fun `a corrupt index is rebuilt from the project files it can still read`() {
        store.save(project(1))
        store.save(project(2))
        File(dir, "index.json").writeText("not json")
        val rebuilt = store.list()
        assertEquals(setOf(id(1), id(2)), rebuilt.map { it.id }.toSet())
        assertTrue(File(dir, "index.json.corrupt").isFile)
    }

    @Test
    fun `listed newest-updated first`() {
        store.save(project(1))
        now = 2_000L
        store.save(project(2))
        assertEquals(listOf(id(2), id(1)), store.list().map { it.id })
    }
}
