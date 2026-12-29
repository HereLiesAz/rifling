package com.azzahid.jezail.core.data.models

/**
 * Pre-build dependency/conflict pass for a declarative patch set. It does not guess missing APK facts:
 * target existence, hashes, component hierarchy and resource references remain the patcher's exact-input checks.
 */
object PatchDependencyResolver {
    fun validate(patchSet: PatchSet) {
        val ops = patchSet.ops
        val conflicts = mutableListOf<String>()

        fun <T> duplicates(values: List<T>, describe: (T) -> String) {
            values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach {
                conflicts += "The same target is changed more than once: ${describe(it)}."
            }
        }

        val attributes = ops.mapNotNull { op ->
            when (op) {
                is PatchOp.SetManifestBoolean -> (op.element to op.attribute)
                is PatchOp.SetManifestInt -> (op.element to op.attribute)
                is PatchOp.SetManifestString -> (op.element to op.attribute)
                else -> null
            }
        }
        duplicates(attributes) { "${it.first} android:${it.second}" }

        duplicates(ops.filterIsInstance<PatchOp.SetManifestPermission>().map { it.name }) { "permission ${it}" }
        duplicates(ops.filterIsInstance<PatchOp.SetManifestMetaData>().map { it.name }) { "application metadata ${it}" }
        duplicates(ops.filterIsInstance<PatchOp.SetManifestComponentEnabled>().map { it.componentType to it.componentName }) {
            "${it.first} ${it.second} enabled state"
        }
        duplicates(ops.filterIsInstance<PatchOp.SetManifestActivityAlias>().map { it.name }) { "activity-alias ${it}" }
        duplicates(ops.filterIsInstance<PatchOp.SetManifestIntentFilter>().map {
            Triple(it.componentType, it.componentName, it.filterIndex)
        }) { "${it.first} ${it.second} intent-filter ${it.third}" }

        val aliasesRemoved = ops.filterIsInstance<PatchOp.SetManifestActivityAlias>()
            .filter { it.mode == "remove" }.map { it.name }.toSet()
        ops.filterIsInstance<PatchOp.SetManifestIntentFilter>()
            .filter { it.componentType == "activity-alias" && it.componentName in aliasesRemoved }
            .forEach { conflicts += "An intent filter cannot be edited on activity-alias ${it.componentName} while that alias is removed." }

        val aliasAdds = ops.mapIndexedNotNull { index, op ->
            (op as? PatchOp.SetManifestActivityAlias)?.takeIf { it.mode == "add" }?.let { it.name to index }
        }.toMap()
        ops.forEachIndexed { index, op ->
            if (op is PatchOp.SetManifestIntentFilter && op.componentType == "activity-alias") {
                val aliasIndex = aliasAdds[op.componentName]
                if (aliasIndex != null && aliasIndex > index) {
                    conflicts += "Add activity-alias ${op.componentName} before adding its intent filters."
                }
            }
        }

        require(conflicts.isEmpty()) {
            "Patch dependency/conflict resolution failed: " + conflicts.distinct().joinToString(" ")
        }
    }
}
