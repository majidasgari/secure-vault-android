package ir.maxv.securevault

import ir.maxv.securevault.core.CredentialFields
import ir.maxv.securevault.core.CredentialMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Searching a credential by its fields — and never by its password. */
class CredentialMatchTest {

    private val entry = CredentialFields(
        site = "nas.local",
        category = "سرور و زیرساخت",
        username = "max@example.com",
        password = "zz-top-secret-9",
        otp = "otpauth://totp/x?secret=JBSWY3DP",
        url = "http://1.234.5.6:5000/admin",
    )

    /** What the search is allowed to see: the four fields, never the secrets. */
    private val searchable = CredentialMatch.searchable(entry)

    @Test
    fun `a user name finds its entry`() {
        assertEquals(listOf("username"), CredentialMatch.matchedFields(searchable, "max@example"))
    }

    @Test
    fun `an address finds its entry`() {
        assertEquals(listOf("url"), CredentialMatch.matchedFields(searchable, "1.234"))
    }

    @Test
    fun `site and category are searched too`() {
        assertEquals(listOf("site"), CredentialMatch.matchedFields(searchable, "nas.local"))
        assertEquals(listOf("category"), CredentialMatch.matchedFields(searchable, "زیرساخت"))
    }

    @Test
    fun `every token must appear in the same field`() {
        // "nas" and "زیرساخت" live in different fields, so no single field matches both.
        assertTrue(CredentialMatch.matchedFields(searchable, "nas زیرساخت").isEmpty())
    }

    @Test
    fun `the password and the one-time secret are not searchable`() {
        // The whole point of the field list: typing a password never finds the entry.
        assertTrue(CredentialMatch.matchedFields(searchable, "zz-top-secret-9").isEmpty())
        assertTrue(CredentialMatch.matchedFields(searchable, "JBSWY3DP").isEmpty())
        assertTrue(searchable.keys.none { it == "password" || it == "otp" })
    }

    @Test
    fun `an empty query matches nothing`() {
        assertTrue(CredentialMatch.matchedFields(searchable, "   ").isEmpty())
    }
}
