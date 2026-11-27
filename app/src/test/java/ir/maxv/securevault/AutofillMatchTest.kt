package ir.maxv.securevault

import ir.maxv.securevault.core.AutofillMatch
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which entry may be offered for a login page.
 *
 * The rules are the desktop's, so both clients offer the same credentials for the same page; the
 * cases below are the ones that decide whether a wrong password could ever be filled.
 */
class AutofillMatchTest {

    @Test
    fun `an exact host wins`() {
        assertEquals(100, AutofillMatch.score("github.com", "github.com"))
        assertEquals(100, AutofillMatch.score("https://github.com/login", "GitHub.com"))
    }

    @Test
    fun `the parent domain answers for a deeper page`() {
        // oauth.bpi.ir is the login page; the stored entry says bpi.ir.
        assertEquals(95, AutofillMatch.score("oauth.bpi.ir", "bpi.ir"))
        assertEquals(95, AutofillMatch.score("accounts.google.com", "google.com"))
    }

    @Test
    fun `the same registrable domain is still offered`() {
        assertEquals(90, AutofillMatch.score("mail.example.com", "drive.example.com"))
        assertEquals(90, AutofillMatch.score("a.github.com", "b.github.com"))
    }

    @Test
    fun `a subdomain entry still answers for its parent page`() {
        // Same registrable domain, so the desktop answers 90 here too — the 80 branch only applies
        // when the registrable domains differ. Offering it is right; the score only orders the list.
        assertEquals(90, AutofillMatch.score("github.com", "gist.github.com"))
    }

    @Test
    fun `an unrelated site is never offered`() {
        assertEquals(0, AutofillMatch.score("github.com", "gitlab.com"))
        assertEquals(0, AutofillMatch.score("bank.com", "bank.com.evil.net"))
        assertEquals(0, AutofillMatch.score("", "github.com"))
    }

    @Test
    fun `the two-label registries keep their suffix`() {
        assertEquals("iust.ac.ir", AutofillMatch.registrableDomain("mail.iust.ac.ir"))
        assertEquals("example.co.uk", AutofillMatch.registrableDomain("a.example.co.uk"))
        assertEquals("najm.ac", AutofillMatch.registrableDomain("git.najm.ac"))
    }

    @Test
    fun `a host is cleaned of scheme port path and www`() {
        assertEquals("github.com", AutofillMatch.normalizeHost("WWW.GitHub.com."))
        assertEquals("bpi.ir", AutofillMatch.normalizeHost("http://user:pw@bpi.ir:8443/login?next=1"))
        assertEquals("localhost", AutofillMatch.normalizeHost("localhost:8788"))
        assertEquals("192.168.1.41", AutofillMatch.normalizeHost("192.168.1.41:443"))
    }

    @Test
    fun `values that are not hosts are refused`() {
        assertEquals("", AutofillMatch.normalizeHost(""))
        assertEquals("", AutofillMatch.normalizeHost("بانک پاسارگاد"))
        assertEquals("", AutofillMatch.normalizeHost("[::1]:8788"))
        assertEquals("", AutofillMatch.normalizeHost("not a host"))
    }

    @Test
    fun `an entry is offered when any of its hosts matches`() {
        val hosts = listOf("بانک پاسارگاد", "https://bpi.ir/", "oauth.bpi.ir")
        assertEquals(100, AutofillMatch.bestScore("oauth.bpi.ir", hosts))
        assertEquals(95, AutofillMatch.bestScore("login.bpi.ir", hosts))
        assertEquals(0, AutofillMatch.bestScore("bankmellat.ir", hosts))
    }
}
