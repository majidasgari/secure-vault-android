package ir.maxv.securevault.core

/**
 * "On this phone: how many files, how many complete, how many bytes still missing."
 *
 * Kept out of the Android layer so the arithmetic — which is what the user reads as a number on
 * screen — is tested instead of being trusted. A blob whose local size differs from the vault's
 * recorded size counts as missing: it cannot be decrypted, so calling it downloaded would be a lie.
 */
object DownloadSummary {

    data class Summary(val files: Int, val downloaded: Int, val remainingBytes: Long) {
        val remainingFiles: Int get() = (files - downloaded).coerceAtLeast(0)
    }

    /**
     * Build the summary from parallel lists: the vault's sizes and each file's local blob length.
     *
     * A local length below zero means "no blob on this device". A stored blob is *not* the same
     * length as the vault's recorded size — it carries a fixed header (52 bytes) — so "here" means
     * the local file is at least as long as the plaintext, never equal to it.
     */
    fun of(sizes: List<Long>, localLengths: List<Long>): Summary {
        require(sizes.size == localLengths.size) { "sizes and localLengths must line up" }
        var downloaded = 0
        var remaining = 0L
        for (index in sizes.indices) {
            val size = sizes[index]
            val local = localLengths[index]
            if (local >= 0 && (size <= 0 || local >= size)) {
                downloaded++
            } else {
                remaining += (size - local.coerceAtLeast(0)).coerceAtLeast(0)
            }
        }
        return Summary(sizes.size, downloaded, remaining)
    }
}
