package ir.maxv.securevault

import ir.maxv.securevault.core.CredentialTemplate
import ir.maxv.securevault.core.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A phone-created entry must read exactly like a migrated one: the templated body is parsed back by
 * the same parser the credential card and the browser add-on use.
 */
class CredentialTemplateTest {

    @Test
    fun `the template round-trips through the parser`() {
        val body = CredentialTemplate.body(
            site = "جیمیل",
            category = "ایمیل",
            username = "me@example.com",
            password = "s3cret",
            url = "https://mail.google.com",
            otp = "otpauth://totp/x?secret=ABC",
        )
        val fields = Credentials.parse(body)
        assertEquals("me@example.com", fields.username)
        assertEquals("s3cret", fields.password)
        assertEquals("https://mail.google.com", fields.url)
        assertEquals("otpauth://totp/x?secret=ABC", fields.otp)
        assertEquals("ایمیل", fields.category)
        assertEquals("جیمیل", fields.site)
        assertTrue("the password line must not be swallowed by the notes section", body.indexOf("گذرواژه") < body.indexOf("## یادداشت"))
    }

    @Test
    fun `an empty field is left out instead of written blank`() {
        val body = CredentialTemplate.body(site = "بانک", username = "u")
        assertTrue("a blank password line reads as \"there is no password\"", !body.contains("گذرواژه"))
        assertTrue(!body.contains("آدرس"))
        assertEquals("u", Credentials.parse(body).username)
    }

    @Test
    fun `the path lands under the credential root and never escapes it`() {
        assertEquals("/رمزها/ایمیل/جیمیل.md", CredentialTemplate.path("جیمیل", "ایمیل"))
        assertEquals("/رمزها/عمومی/بانک.md", CredentialTemplate.path("بانک"))
        assertEquals("/رمزها/عمومی/a-b.md", CredentialTemplate.path("a/b"))
    }
}
