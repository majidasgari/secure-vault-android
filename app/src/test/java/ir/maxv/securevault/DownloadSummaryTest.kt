package ir.maxv.securevault

import ir.maxv.securevault.core.DownloadSummary
import org.junit.Assert.assertEquals
import org.junit.Test

/** The numbers the front page shows: files present, files whole, bytes still to fetch. */
class DownloadSummaryTest {

    @Test
    fun `absent blobs are missing and their size is what is left`() {
        val summary = DownloadSummary.of(sizes = listOf(100L, 200L), localLengths = listOf(100L, -1L))
        assertEquals(2, summary.files)
        assertEquals(1, summary.downloaded)
        assertEquals(1, summary.remainingFiles)
        assertEquals(200L, summary.remainingBytes)
    }

    @Test
    fun `a stored blob is longer than the plaintext and still counts as complete`() {
        // Every blob on disk is the plaintext plus a 52-byte header — the reason an equality
        // check reported the whole vault as missing.
        val summary = DownloadSummary.of(sizes = listOf(1000L), localLengths = listOf(1052L))
        assertEquals(1, summary.downloaded)
        assertEquals(0L, summary.remainingBytes)
    }

    @Test
    fun `a truncated blob counts as missing, not as downloaded`() {
        val summary = DownloadSummary.of(sizes = listOf(500L), localLengths = listOf(120L))
        assertEquals(0, summary.downloaded)
        assertEquals(380L, summary.remainingBytes)
    }

    @Test
    fun `an unrecorded size counts any present blob as complete`() {
        // Attachments carry size 0 in the index: the blob's presence is all we can check.
        val summary = DownloadSummary.of(sizes = listOf(0L), localLengths = listOf(4096L))
        assertEquals(1, summary.downloaded)
        assertEquals(0L, summary.remainingBytes)
    }

    @Test
    fun `everything present means nothing left`() {
        val summary = DownloadSummary.of(
            sizes = listOf(10L, 20L, 30L),
            localLengths = listOf(10L, 20L, 30L),
        )
        assertEquals(3, summary.downloaded)
        assertEquals(0, summary.remainingFiles)
        assertEquals(0L, summary.remainingBytes)
    }

    @Test
    fun `mismatched lists are refused instead of producing a wrong count`() {
        try {
            DownloadSummary.of(sizes = listOf(1L), localLengths = emptyList())
            throw AssertionError("a mismatched pair must not pass silently")
        } catch (expected: IllegalArgumentException) {
            // exactly what should happen
        }
    }
}
