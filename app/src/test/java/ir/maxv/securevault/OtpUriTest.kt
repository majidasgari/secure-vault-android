package ir.maxv.securevault

import ir.maxv.securevault.core.OtpUriParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** A scanned QR must produce the same entry an Authenticator export would. */
class OtpUriTest {

    @Test
    fun `a standard totp uri is read`() {
        val parsed = OtpUriParser.parse(
            "otpauth://totp/Google:me%40example.com?secret=JBSWY3DPEHPK3PXP&issuer=Google&digits=6&period=30"
        )
        assertNotNull(parsed)
        assertEquals("Google", parsed!!.issuer)
        assertEquals("me@example.com", parsed.account)
        assertEquals("JBSWY3DPEHPK3PXP", parsed.secret)
        assertEquals("Google", parsed.suggestedSite)
        assertEquals(6, parsed.digits)
        assertEquals(30, parsed.period)
    }

    @Test
    fun `a uri without an issuer falls back to the account`() {
        val parsed = OtpUriParser.parse("otpauth://totp/me@example.com?secret=ABC234")
        assertEquals("me@example.com", parsed!!.suggestedSite)
        assertEquals("me@example.com", parsed.account)
        assertEquals(30, parsed.period)
    }

    @Test
    fun `a uri with only an issuer in the label is fine`() {
        val parsed = OtpUriParser.parse("otpauth://totp/GitHub?secret=XYZ&issuer=GitHub")
        assertEquals("GitHub", parsed!!.suggestedSite)
        assertEquals("GitHub", parsed.account)
    }

    @Test
    fun `persian and percent-encoded labels are decoded`() {
        val parsed = OtpUriParser.parse("otpauth://totp/%D8%A8%D8%A7%D9%86%DA%A9:%D9%85%D9%86?secret=Q1")
        assertEquals("بانک", parsed!!.issuer)
        assertEquals("من", parsed.account)
    }

    @Test
    fun `anything that is not an otpauth uri is refused`() {
        assertNull(OtpUriParser.parse(null))
        assertNull(OtpUriParser.parse(""))
        assertNull(OtpUriParser.parse("https://example.com"))
        assertNull(OtpUriParser.parse("otpauth://totp/NoSecret?issuer=X"))
    }
}
