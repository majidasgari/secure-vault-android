package ir.maxv.securevault.core

/**
 * An `otpauth://` URI, read from a QR code the way Authenticator apps show it.
 *
 * The vault stores the *URI* in the entry's «کد یکبارمصرف» line (that is what the migration wrote and
 * what the credential card and the browser add-on read), so scanning only has to normalise what the
 * camera saw and pull out the label for a new entry's title and username.
 */
data class OtpUri(
    val uri: String,
    val issuer: String = "",
    val account: String = "",
    val secret: String = "",
    val digits: Int = 6,
    val period: Int = 30,
) {
    /** What a new entry should be called: the issuer when the QR carries one, else the account. */
    val suggestedSite: String get() = issuer.ifBlank { account }
}

object OtpUriParser {

    /** Parse a scanned value; `null` when it is not an otpauth URI (a random QR, a URL, …). */
    fun parse(raw: String?): OtpUri? {
        val text = raw?.trim().orEmpty()
        if (!text.startsWith("otpauth://", ignoreCase = true)) return null
        val question = text.indexOf('?')
        val head = if (question < 0) text else text.substring(0, question)
        val query = if (question < 0) "" else text.substring(question + 1)
        val label = head.substringAfter("otpauth://totp/", "").ifEmpty {
            head.substringAfter("otpauth://hotp/", "")
        }
        val decodedLabel = decode(label)
        // "Issuer:account" is the standard label; either half may be missing.
        val issuerInLabel = decodedLabel.substringBefore(":", "").trim()
        val account = if (decodedLabel.contains(":")) decodedLabel.substringAfter(":") else decodedLabel
        var secret = ""
        var issuer = ""
        var digits = 6
        var period = 30
        for (pair in query.split("&")) {
            if (pair.isEmpty()) continue
            val key = pair.substringBefore("=").lowercase()
            val value = decode(pair.substringAfter("=", ""))
            when (key) {
                "secret" -> secret = value
                "issuer" -> issuer = value.trim()
                "digits" -> digits = value.toIntOrNull() ?: digits
                "period" -> period = value.toIntOrNull() ?: period
            }
        }
        if (secret.isEmpty()) return null
        return OtpUri(
            uri = text,
            issuer = issuer.ifBlank { issuerInLabel },
            account = account.trim(),
            secret = secret,
            digits = digits,
            period = period,
        )
    }

    private fun decode(value: String): String = try {
        java.net.URLDecoder.decode(value, "UTF-8")
    } catch (e: Exception) {
        value
    }
}
