package com.dsh.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class SecretCipherTest {

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = SecretCipher { key }

    @Test
    fun roundTripDoesNotStorePlaintext() {
        val sealed = cipher.encrypt("remote-secret-token")
        assertTrue(cipher.isEncrypted(sealed))
        assertFalse(sealed.contains("remote-secret-token"))
        assertEquals("remote-secret-token", cipher.decrypt(sealed))
        // Fresh IV each time.
        assertNotEquals(sealed, cipher.encrypt("remote-secret-token"))
    }

    @Test
    fun emptyStaysEmptyAndLegacyPlaintextPassesThrough() {
        assertEquals("", cipher.encrypt(""))
        assertEquals("", cipher.decrypt(""))
        assertEquals("legacy-token", cipher.decrypt("legacy-token"))
    }

    @Test
    fun tamperedOrForeignCiphertextIsRejected() {
        val sealed = cipher.encrypt("token")
        val raw = java.util.Base64.getDecoder().decode(sealed.removePrefix("ks1:"))
        raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 1).toByte()
        assertNull(cipher.decrypt("ks1:" + java.util.Base64.getEncoder().encodeToString(raw)))

        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertNull(SecretCipher { otherKey }.decrypt(sealed))
        assertNull(cipher.decrypt("ks1:not-base64!"))
    }

    @Test
    fun cachesKeyAcrossCallsAndReloadsAfterInvalidKeyException() {
        var calls = 0
        val cachedCipher = SecretCipher {
            calls++
            key
        }
        val a = cachedCipher.encrypt("one")
        val b = cachedCipher.encrypt("two")
        assertEquals("one", cachedCipher.decrypt(a))
        assertEquals("two", cachedCipher.decrypt(b))
        assertEquals("keyProvider must be cached across repeated encrypt/decrypt calls", 1, calls)

        // Инвалидация при InvalidKeyException на encrypt: первый ключ невалидной длины (3 байта AES),
        // второй — рабочий 256-битный ключ.
        var reloadEncryptCalls = 0
        val badKey = javax.crypto.spec.SecretKeySpec(byteArrayOf(1, 2, 3), "AES")
        val recoveringEncrypt = SecretCipher {
            reloadEncryptCalls++
            if (reloadEncryptCalls == 1) badKey else key
        }
        val recovered = recoveringEncrypt.encrypt("secret")
        assertEquals(2, reloadEncryptCalls)
        assertEquals("secret", recoveringEncrypt.decrypt(recovered))
        assertEquals("after recovery the valid key stays cached", 2, reloadEncryptCalls)

        // Инвалидация при InvalidKeyException на decrypt.
        var reloadDecryptCalls = 0
        val recoveringDecrypt = SecretCipher {
            reloadDecryptCalls++
            if (reloadDecryptCalls == 1) badKey else key
        }
        assertEquals("secret", recoveringDecrypt.decrypt(recovered))
        assertEquals(2, reloadDecryptCalls)
    }

    @Test
    fun aadBindsCiphertextToRecordContext() {
        val sealed = cipher.encrypt("top-secret", aad = "host:remote-1")
        assertTrue(cipher.isEncrypted(sealed))
        assertTrue(cipher.isV2Encrypted(sealed))
        assertEquals("top-secret", cipher.decrypt(sealed, aad = "host:remote-1"))
        assertNull(cipher.decrypt(sealed, aad = "host:remote-2"))
        assertNull(cipher.decrypt(sealed))
        assertNull(cipher.decrypt("legacy-token", aad = "host:remote-1", allowLegacyPlaintext = false))
    }
}
