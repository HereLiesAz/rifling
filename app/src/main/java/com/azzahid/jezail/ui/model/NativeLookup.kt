package com.azzahid.jezail.ui.model

/** One function range that covers an address, and how far into it the address is. */
data class NativeCandidateUi(val name: String, val offset: Long)

sealed interface NativeLookupResult {
    data object ChooseLibrary : NativeLookupResult
    data object EnterAddress : NativeLookupResult
    data object InvalidAddress : NativeLookupResult
    /** [total] ranges cover the address; [candidates] are the first [NativeLookup.MAX]. */
    data class Found(val candidates: List<NativeCandidateUi>, val total: Int, val inventoryIncomplete: Boolean) : NativeLookupResult
}

/**
 * Offline lookup of an ELF virtual address in the retained native functions of one exact library entry. Candidates are the ranges that
 * cover the address, never the nearest symbol; the address is not a live program counter. Pure, so the screen and the tests share it.
 */
object NativeLookup {
    const val MAX = 8

    /** A hexadecimal address with an optional `0x`, or null when the text is not one (or does not fit in 63 bits). */
    fun parseAddress(text: String): Long? =
        text.trim().removePrefix("0x").removePrefix("0X")
            .takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }
            ?.toLongOrNull(16)?.takeIf { it >= 0 }

    fun resolve(lookup: NativeLookupUi, library: String, addressText: String): NativeLookupResult {
        if (library !in lookup.libraries) return NativeLookupResult.ChooseLibrary
        if (addressText.isBlank()) return NativeLookupResult.EnterAddress
        val address = parseAddress(addressText) ?: return NativeLookupResult.InvalidAddress
        val covering = lookup.ranges.filter {
            it.library == library && address >= it.start && (if (it.size == 0L) address == it.start else address - it.start < it.size)
        }.sortedWith(compareBy<NativeRangeUi> { it.start }.thenBy { it.name }.thenBy { it.size })
        return NativeLookupResult.Found(
            covering.take(MAX).map { NativeCandidateUi(it.name, address - it.start) }, covering.size, lookup.inventoryIncomplete,
        )
    }

    /** The lines the screen shows for a result. */
    fun describe(result: NativeLookupResult): List<String> = when (result) {
        NativeLookupResult.ChooseLibrary -> listOf("Choose the exact ABI/library entry")
        NativeLookupResult.EnterAddress -> listOf("Enter an address from the supplied build")
        NativeLookupResult.InvalidAddress -> listOf("Invalid hexadecimal address")
        is NativeLookupResult.Found -> buildList {
            add(
                if (result.total == 0) "No retained symbol covers this address"
                else "${result.total} retained candidate ranges" + if (result.total > 1) " · Ambiguous" else ""
            )
            result.candidates.forEach { add(it.name + " + 0x" + it.offset.toString(16)) }
            if (result.total > result.candidates.size) add("${result.total - result.candidates.size} more candidates in the export")
            if (result.inventoryIncomplete) add("Inventory incomplete; additional candidates may exist")
        }
    }
}
