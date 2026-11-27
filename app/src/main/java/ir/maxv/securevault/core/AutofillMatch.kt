package ir.maxv.securevault.core

import java.net.IDN
import java.util.Locale

/**
 * Which stored credential belongs to the page the user is logging into.
 *
 * A Kotlin twin of the desktop's host rules (`src/vault/core/credentials.py`), because a wrong
 * match here means filling someone else's password into a login form — the one mistake this app
 * must not make. Pure functions only, so the rules are tested on the JVM without Android.
 */
object AutofillMatch {

    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    private val HOST = Regex("""^[a-z0-9][a-z0-9._-]*\.[a-z]{2,}$""")
    private val LOCAL = setOf("localhost")

    /** Country-code registries that hand out two-label suffixes (`iust.ac.ir`, `x.co.uk`). */
    private val TWO_LABEL_TLDS = setOf(
        "ir", "uk", "au", "nz", "jp", "br", "tr", "in", "za", "kr", "cn", "tw", "hk", "sg",
        "mx", "ar", "il", "sa", "ae", "my", "id", "th", "vn", "pk", "bd", "ng", "ke", "eg",
        "pl", "ru", "gr", "pt", "es", "it", "se", "no", "nl", "ch", "at", "be", "dk", "fi",
    )

    /** The recognised second-level labels of those registries. */
    private val SECOND_LEVELS = setOf(
        "ac", "co", "com", "net", "org", "gov", "go", "edu", "sch", "or", "ne", "gen",
        "firm", "ind", "mil", "id", "web", "info", "biz", "nom", "res", "gob", "gouv",
        "ltd", "plc", "me",
    )

    /**
     * The bare host of a URL or host string (`""` when there is none).
     *
     * Strips the scheme, userinfo, path/query/fragment, a port and a leading `www.`, lowercases and
     * IDNA-encodes the result; anything that is not host-shaped becomes `""` (an address, a title
     * or a Persian sentence must never be treated as a host).
     */
    fun normalizeHost(value: String): String {
        var text = value.trim()
        if (text.isEmpty()) return ""
        if (text.contains("://")) text = text.substringAfter("://")
        for (separator in listOf("/", "?", "#", " ")) {
            val cut = text.indexOf(separator)
            if (cut >= 0) text = text.substring(0, cut)
        }
        if (text.contains("@")) text = text.substringAfterLast("@")
        text = when {
            text.startsWith("[") -> text.substringBefore("]").removePrefix("[")
            text.count { it == ':' } == 1 -> text.substringBefore(":")
            else -> text
        }
        text = text.trim().trim('.').lowercase(Locale.ROOT)
        if (text.startsWith("www.")) text = text.removePrefix("www.")
        if (!hostShaped(text)) return ""
        return try {
            IDN.toASCII(text)
        } catch (e: Exception) {
            text
        }
    }

    /** Best-effort eTLD+1 (`iust.ac.ir` → `iust.ac.ir`, `mail.example.com` → `example.com`). */
    fun registrableDomain(host: String): String {
        val name = host.trim().lowercase(Locale.ROOT)
        if (name.isEmpty() || IPV4.matches(name) || name in LOCAL) return name
        val labels = name.split(".")
        if (labels.size <= 2) return name
        if (labels.last() in TWO_LABEL_TLDS && labels[labels.size - 2] in SECOND_LEVELS) {
            return labels.takeLast(3).joinToString(".")
        }
        return labels.takeLast(2).joinToString(".")
    }

    /**
     * How well [candidate] answers for [pageHost]: `100` exact, `95` the candidate is a parent of
     * the page (`oauth.bpi.ir` vs `bpi.ir`), `90` same registrable domain, `80` the candidate is a
     * subdomain of the page, `0` no relationship at all.
     */
    fun score(pageHost: String, candidate: String): Int {
        val page = normalizeHost(pageHost)
        val other = normalizeHost(candidate)
        if (page.isEmpty() || other.isEmpty()) return 0
        if (page == other) return 100
        if (page.endsWith(".$other")) return 95
        if (registrableDomain(page) == registrableDomain(other)) return 90
        if (other.endsWith(".$page")) return 80
        return 0
    }

    /**
     * The best score any of an entry's hosts earns for this page (`0` = do not offer it).
     *
     * An entry carries several host-shaped values — the site line, the address, sometimes the
     * title — and one of them matching is enough: the desktop offers the same entry for the same
     * page, so both clients list the same credentials.
     */
    fun bestScore(pageHost: String, hosts: List<String>): Int =
        hosts.maxOfOrNull { score(pageHost, it) } ?: 0

    private fun hostShaped(text: String): Boolean =
        HOST.matches(text) || IPV4.matches(text) || text in LOCAL
}
