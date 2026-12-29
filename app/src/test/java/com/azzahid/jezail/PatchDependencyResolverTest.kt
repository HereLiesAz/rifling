package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PatchDependencyResolverTest {
    private val sha = "a".repeat(64)

    @Test fun rejectsDuplicateManifestTargetsBeforeBuild() {
        val patch = PatchSet("duplicates", "duplicate permissions", listOf(
            PatchOp.SetManifestPermission(sha, "android.permission.INTERNET", true),
            PatchOp.SetManifestPermission(sha, "android.permission.INTERNET", false),
        ))
        val error = assertThrows(IllegalArgumentException::class.java) { patch.validate() }
        assertTrue(error.message!!.contains("dependency/conflict resolution"))
        assertTrue(error.message!!.contains("permission android.permission.INTERNET"))
    }

    @Test fun rejectsEditingAnAliasThatTheSameSetRemoves() {
        val patch = PatchSet("removed-alias", "remove and edit alias", listOf(
            PatchOp.SetManifestActivityAlias(sha, "remove", "com.example.Alias", null, null, null, null, null),
            PatchOp.SetManifestIntentFilter(sha, "activity-alias", "com.example.Alias", 0, "add",
                listOf("android.intent.action.VIEW"), emptyList(), emptyList()),
        ))
        assertThrows(IllegalArgumentException::class.java) { patch.validate() }
    }

    @Test fun requiresAliasCreationBeforeItsIntentFilter() {
        val alias = PatchOp.SetManifestActivityAlias(
            sha, "add", "com.example.Alias", "com.example.MainActivity", true, false, null, null,
        )
        val filter = PatchOp.SetManifestIntentFilter(
            sha, "activity-alias", "com.example.Alias", 0, "add",
            listOf("android.intent.action.VIEW"), emptyList(), emptyList(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            PatchSet("wrong-order", "filter before alias", listOf(filter, alias)).validate()
        }
        PatchSet("right-order", "alias before filter", listOf(alias, filter)).validate()
    }
}
