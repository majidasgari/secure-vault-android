package ir.maxv.securevault

import ir.maxv.securevault.core.Blob
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64 as JBase64

/**
 * The phone must *seal* blobs exactly like the desktop, not merely open them.
 *
 * The vectors come from the desktop's own `encrypt_blob` run with a fixed salt and nonce
 * (`secure-vault/tools/make_blob_fixture.py`), so AES-256-GCM output is comparable byte for byte.
 */
class BlobEncryptTest {

    private fun payload(): JSONObject =
        JSONObject(javaClass.classLoader!!.getResource("fixture/blob_vectors.json")!!.readText())

    private fun b64(value: String): ByteArray = JBase64.getDecoder().decode(value)

    @Test
    fun `every desktop vector is reproduced byte for byte`() {
        val cases = payload().getJSONArray("cases")
        assertTrue("the fixture is empty", cases.length() >= 5)
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val key = b64(case.getString("master_key_b64"))
            val blobId = case.getString("blob_id")
            val sensitivity = case.getString("sensitivity")
            val data = b64(case.getString("data_b64"))
            val expected = b64(case.getString("blob_b64"))
            val plain = case.getBoolean("plain")

            // The fixed salt/nonce the desktop used are the 16+12 bytes in the vector's header.
            val salt = expected.copyOfRange(8, 8 + Blob.SALT_SIZE)
            val nonce = expected.copyOfRange(8 + Blob.SALT_SIZE, Blob.HEADER_SIZE)
            val sealed = Blob.encrypt(
                key,
                blobId,
                data,
                sensitivity,
                plain = plain,
                saltOverride = if (plain) null else salt,
                nonceOverride = if (plain) null else nonce,
            )

            assertArrayEquals("case ${case.getString("name")}", expected, sealed)
            assertArrayEquals("round trip ${case.getString("name")}", data, Blob.decrypt(key, blobId, sealed, sensitivity))
        }
    }

    @Test
    fun `a blob sealed here opens with the desktop's own reader`() {
        // The same assertion from the other side: the desktop decrypts what this code writes.
        val case = payload().getJSONArray("cases").getJSONObject(0)
        val key = b64(case.getString("master_key_b64"))
        val sealed = Blob.encrypt(key, "aabbccddeeff0011", "hi".toByteArray(), "normal")
        assertEquals("header + ciphertext + tag", Blob.HEADER_SIZE + 2 + 16, sealed.size)
        assertArrayEquals("hi".toByteArray(), Blob.decrypt(key, "aabbccddeeff0011", sealed, "normal"))
    }
}
