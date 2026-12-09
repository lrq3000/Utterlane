package io.github.lrq3000.utterlane.hub

import org.junit.Assert.*
import org.junit.Test

/** Caps and refusals applied to a repository before anything is stored. */
class HubImportPolicyTest {
    private fun file(name: String, bytes: Long, hash: String? = "a".repeat(64)) = HubFile(name, bytes, hash)
    private fun repository(vararg files: HubFile) = HubRepository("o/r", "R", "cc-by-4.0", "abc", files.toList())

    @Test fun filesWithoutADigestAreRejectedInsteadOfDownloaded() {
        val selection = HubImportPolicy.select(repository(
            file("q4.gguf", 100),
            file("q8.gguf", 200, hash = null)
        ))
        assertEquals(listOf("q4.gguf"), selection.usable.map { it.name })
        assertEquals(HubRejectReason.NO_HASH, selection.rejected.single().reason)
    }

    @Test fun filesWithoutASizeAreRejected() {
        val selection = HubImportPolicy.select(repository(file("q4.gguf", 0)))
        assertFalse(selection.canImport)
        assertEquals(HubRejectReason.UNKNOWN_SIZE, selection.rejected.single().reason)
    }

    @Test fun perFileAndTotalCapsAreEnforced() {
        val tooLarge = HubImportPolicy.select(repository(file("huge.gguf", HubImportPolicy.MAX_FILE_BYTES + 1)))
        assertEquals(HubRejectReason.TOO_LARGE, tooLarge.rejected.single().reason)

        // Four 2.1 GB files fit per-file but not in the 8 GB total budget.
        val total = HubImportPolicy.select(repository(*(0 until 4).map {
            file("q$it.gguf", HubImportPolicy.MAX_TOTAL_BYTES / 4 + HubImportPolicy.MAX_TOTAL_BYTES / 8)
        }.toTypedArray()))
        assertTrue(total.usable.isNotEmpty())
        assertTrue(total.totalBytes <= HubImportPolicy.MAX_TOTAL_BYTES)
        assertTrue(total.rejected.any { it.reason == HubRejectReason.OVER_TOTAL_BUDGET })
    }

    @Test fun theFileCountIsCapped() {
        val files = (0 until HubImportPolicy.MAX_FILES + 2).map { file("q$it.gguf", 1024) }.toTypedArray()
        val selection = HubImportPolicy.select(repository(*files))
        assertEquals(HubImportPolicy.MAX_FILES, selection.usable.size)
        assertEquals(2, selection.rejected.count { it.reason == HubRejectReason.TOO_MANY_FILES })
    }

    @Test fun usableFilesAreOrderedSmallestFirst() {
        val selection = HubImportPolicy.select(repository(
            file("q8.gguf", 300), file("q3.gguf", 100), file("q6.gguf", 200)))
        assertEquals(listOf("q3.gguf", "q6.gguf", "q8.gguf"), selection.usable.map { it.name })
        assertEquals(600L, selection.totalBytes)
    }

    @Test fun aRepositoryWithoutAUsableFileCannotBeImported() {
        assertFalse(HubImportPolicy.select(repository()).canImport)
        assertFalse(HubImportPolicy.select(repository(file("a.gguf", 0, null))).canImport)
    }
}
