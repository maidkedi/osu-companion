package com.osuchat.app

import com.osuchat.app.data.preferences.CredentialCipher
import com.osuchat.app.data.preferences.CredentialEncryptionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class CredentialCipherTest {

    private fun generateAesKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun decryptDetailed_returnsSuccessForLegacyPlaintext() {
        val result = CredentialCipher.decryptDetailed("legacy-raw-token", generateAesKey())
        assertEquals(CredentialCipher.DecryptResult.Success("legacy-raw-token"), result)
    }

    @Test
    fun decryptDetailed_returnsPermanentFailureOnWrongKeyOrBadTag() {
        val key1 = generateAesKey()
        val key2 = generateAesKey()
        val encrypted = CredentialCipher.encrypt("secret-token-123", key1)

        val result = CredentialCipher.decryptDetailed(encrypted, key2)
        assertEquals(CredentialCipher.DecryptResult.PermanentFailure, result)
        assertNull(CredentialCipher.decrypt(encrypted, key2))
    }

    @Test
    fun decryptDetailed_returnsPermanentFailureOnCorruptedBase64OrShortPayload() {
        assertEquals(
            CredentialCipher.DecryptResult.PermanentFailure,
            CredentialCipher.decryptDetailed("enc:v1:!!!not-base64!!!", generateAesKey())
        )
        val tooShort = "enc:v1:" + Base64.getEncoder().encodeToString(ByteArray(8))
        assertEquals(
            CredentialCipher.DecryptResult.PermanentFailure,
            CredentialCipher.decryptDetailed(tooShort, generateAesKey())
        )
    }

    @Test
    fun decryptDetailed_returnsTransientFailureWhenKeyStoreUnavailable() {
        val encrypted = CredentialCipher.encrypt("secret-token-456", generateAesKey())
        // In JVM unit tests AndroidKeyStore provider is unavailable -> TransientFailure (must not wipe)
        val result = CredentialCipher.decryptDetailed(encrypted, keyOverride = null)
        assertEquals(CredentialCipher.DecryptResult.TransientFailure, result)
    }

    @Test
    fun encrypt_throwsInsteadOfReturningPlaintextWhenKeyStoreUnavailable() {
        try {
            CredentialCipher.encrypt("must-not-be-stored-plaintext", keyOverride = null)
            fail("Expected CredentialEncryptionException when AndroidKeyStore is unavailable")
        } catch (e: CredentialEncryptionException) {
            assertTrue(e.message!!.contains("AndroidKeyStore"))
        }
    }
}
