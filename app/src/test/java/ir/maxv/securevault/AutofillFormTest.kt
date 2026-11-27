package ir.maxv.securevault

import ir.maxv.securevault.core.AutofillForm
import ir.maxv.securevault.core.AutofillKind
import ir.maxv.securevault.core.FieldInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which box of a login form gets which value.
 *
 * The failure that matters: a password typed into the *visible* user-name box. So every unclear
 * field must come back NONE, and a form that only asks for the user name (a bank's first step) must
 * not be given a password.
 */
class AutofillFormTest {

    @Test
    fun `hints decide the two boxes`() {
        val form = listOf(
            FieldInfo("u1", hints = listOf("username")),
            FieldInfo("p1", hints = listOf("current-password"), password = true),
        )
        assertEquals("u1" to "p1", AutofillForm.choose(form))
    }

    @Test
    fun `a hint spelled with dashes or capitals still counts`() {
        assertEquals(
            AutofillKind.PASSWORD,
            AutofillForm.kindOf(FieldInfo("x", hints = listOf("current-Password"))),
        )
        assertEquals(AutofillKind.USERNAME, AutofillForm.kindOf(FieldInfo("x", hints = listOf("E-Mail"))))
    }

    @Test
    fun `a sign-up form is left alone`() {
        val form = listOf(
            FieldInfo("u", hints = listOf("username")),
            FieldInfo("p", hints = listOf("new-password"), password = true),
        )
        // The new-password box is never filled; the user name may still be offered.
        assertEquals("u" to null, AutofillForm.choose(form))
    }

    @Test
    fun `a bank's first step asks only for the user name`() {
        val form = listOf(FieldInfo("user", hints = listOf("username")))
        assertEquals("user" to null, AutofillForm.choose(form))
    }

    @Test
    fun `an unlabelled password input is still recognised`() {
        val form = listOf(
            FieldInfo("a", name = "userName"),
            FieldInfo("b", password = true),
        )
        assertEquals("a" to "b", AutofillForm.choose(form))
    }

    @Test
    fun `a form with nothing login-shaped gets nothing`() {
        val form = listOf(
            FieldInfo("q", name = "searchBox"),
            FieldInfo("c", name = "captcha"),
        )
        assertEquals(null to null, AutofillForm.choose(form))
        assertNull(AutofillForm.choose(emptyList()).first)
    }
}
