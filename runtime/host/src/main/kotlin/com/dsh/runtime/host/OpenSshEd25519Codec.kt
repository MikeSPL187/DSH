package com.dsh.runtime.host

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Кодек `openssh-key-v1` и JCA RFC 8410 DER -> OpenSSH для клиентских ключей `ssh-ed25519`.
 *
 * Не импортирует API 33+ интерфейсы (`EdECPrivateKey` / `EdECPublicKey`), чтобы оставаться
 * полностью совместимым с `minSdk = 26` и проверкой `:app:lintRelease` (`NewApi`).
 */
internal object OpenSshEd25519Codec {
    private const val OPENSSH_PEM_BEGIN = "-----BEGIN OPENSSH PRIVATE KEY-----"
    private const val OPENSSH_PEM_END = "-----END OPENSSH PRIVATE KEY-----"
    private val OPENSSH_AUTH_MAGIC = "openssh-key-v1\u0000".toByteArray(Charsets.US_ASCII)
    // RFC 8410 Ed25519 OID 1.3.101.112 = 06 03 2B 65 70
    private val ED25519_OID = byteArrayOf(0x06, 0x03, 0x2B, 0x65, 0x70)

    internal data class ParsedEd25519Key(
        val normalizedPem: String,
        val publicKeyBytes: ByteArray,
        val publicKeyBlob: ByteArray,
        val fingerprintSha256: String,
        val comment: String,
    )

    fun generateViaJcaEd25519(comment: String): String {
        val kp = runCatching {
            KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        }.getOrElse { err ->
            throw IllegalStateException("Ed25519 key generation requires Linux rootfs on this Android version", err)
        }
        val pkcs8 = kp.private?.encoded ?: error("Ed25519 private key encoding unavailable")
        val x509 = kp.public?.encoded ?: error("Ed25519 public key encoding unavailable")
        val seed32 = ByteArray(32)
        try {
            extractEd25519SeedFromPkcs8(pkcs8).copyInto(seed32)
            val pub32 = extractEd25519PubFromX509(x509)
            return encodeOpenSshEd25519Pem(seed32, pub32, comment)
        } finally {
            pkcs8.fill(0)
            seed32.fill(0)
        }
    }

    fun extractEd25519SeedFromPkcs8(der: ByteArray): ByteArray {
        val oidIdx = indexOfBytes(der, ED25519_OID)
        require(oidIdx >= 0) { "PKCS#8 does not contain Ed25519 OID 1.3.101.112" }
        var pos = oidIdx + ED25519_OID.size
        if (pos + 2 <= der.size && der[pos] == 0x05.toByte() && der[pos + 1] == 0x00.toByte()) {
            pos += 2
        }
        require(
            pos + 4 + 32 <= der.size &&
                der[pos] == 0x04.toByte() &&
                der[pos + 1] == 0x22.toByte() &&
                der[pos + 2] == 0x04.toByte() &&
                der[pos + 3] == 0x20.toByte(),
        ) { "Unexpected PKCS#8 Ed25519 private key structure" }
        return der.copyOfRange(pos + 4, pos + 4 + 32)
    }

    fun extractEd25519PubFromX509(der: ByteArray): ByteArray {
        val oidIdx = indexOfBytes(der, ED25519_OID)
        require(oidIdx >= 0) { "X.509 SPKI does not contain Ed25519 OID 1.3.101.112" }
        var pos = oidIdx + ED25519_OID.size
        if (pos + 2 <= der.size && der[pos] == 0x05.toByte() && der[pos + 1] == 0x00.toByte()) {
            pos += 2
        }
        require(
            pos + 3 + 32 <= der.size &&
                der[pos] == 0x03.toByte() &&
                der[pos + 1] == 0x21.toByte() &&
                der[pos + 2] == 0x00.toByte(),
        ) { "Unexpected X.509 Ed25519 public key structure" }
        return der.copyOfRange(pos + 3, pos + 3 + 32)
    }

    fun encodeOpenSshEd25519Pem(seed32: ByteArray, pub32: ByteArray, comment: String): String {
        require(seed32.size == 32 && pub32.size == 32) { "Ed25519 seed and public key must be 32 bytes" }
        val pubBlob = buildSshPayload {
            writeSshString("ssh-ed25519")
            writeSshBytes(pub32)
        }
        val checkInt = SecureRandom().nextInt()
        val priv64 = ByteArray(64)
        try {
            seed32.copyInto(priv64, destinationOffset = 0)
            pub32.copyInto(priv64, destinationOffset = 32)
            val privSection = buildSshPayload {
                writeInt(checkInt)
                writeInt(checkInt)
                writeSshString("ssh-ed25519")
                writeSshBytes(pub32)
                writeSshBytes(priv64)
                writeSshString(SshKeyManager.sanitizeComment(comment))
                var padByte = 1
                while (size() % 8 != 0) {
                    writeByte(padByte++)
                }
            }
            val fullBlob = buildSshPayload {
                write(OPENSSH_AUTH_MAGIC)
                writeSshString("none")
                writeSshString("none")
                writeSshBytes(ByteArray(0))
                writeInt(1)
                writeSshBytes(pubBlob)
                writeSshBytes(privSection)
            }
            val b64 = Base64.getEncoder().encodeToString(fullBlob)
            return buildString {
                appendLine(OPENSSH_PEM_BEGIN)
                b64.chunked(70).forEach { appendLine(it) }
                appendLine(OPENSSH_PEM_END)
            }
        } finally {
            priv64.fill(0)
        }
    }

    fun parsePrivateKey(rawPem: String): ParsedEd25519Key {
        val normalizedText = rawPem.replace("\r\n", "\n").replace('\r', '\n').trim()
        require(normalizedText.startsWith(OPENSSH_PEM_BEGIN) && normalizedText.endsWith(OPENSSH_PEM_END)) {
            "Expected unencrypted OpenSSH private key ($OPENSSH_PEM_BEGIN)"
        }
        val bodyB64 = normalizedText
            .removePrefix(OPENSSH_PEM_BEGIN)
            .removeSuffix(OPENSSH_PEM_END)
            .lines()
            .joinToString("") { it.trim() }
        require(bodyB64.isNotEmpty() && bodyB64.length <= 32_768) { "Invalid OpenSSH private key payload" }
        val decoded = try {
            Base64.getDecoder().decode(bodyB64)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Malformed Base64 in OpenSSH private key", e)
        }

        require(decoded.size > OPENSSH_AUTH_MAGIC.size) { "Truncated OpenSSH key" }
        for (i in OPENSSH_AUTH_MAGIC.indices) {
            require(decoded[i] == OPENSSH_AUTH_MAGIC[i]) { "Invalid OpenSSH key magic header" }
        }
        val buf = ByteBuffer.wrap(decoded, OPENSSH_AUTH_MAGIC.size, decoded.size - OPENSSH_AUTH_MAGIC.size)
            .order(ByteOrder.BIG_ENDIAN)

        val cipherName = buf.readSshString()
        val kdfName = buf.readSshString()
        val kdfOptions = buf.readSshBytes()
        require(cipherName == "none" && kdfName == "none" && kdfOptions.isEmpty()) {
            "Encrypted SSH private keys are not supported; remove passphrase first or generate a new Ed25519 key"
        }
        val numKeys = buf.readUint32Int()
        require(numKeys == 1) { "OpenSSH key bundle must contain exactly 1 key" }

        val pubBlob = buf.readSshBytes()
        val pubBuf = ByteBuffer.wrap(pubBlob).order(ByteOrder.BIG_ENDIAN)
        val pubKeyType = pubBuf.readSshString()
        require(pubKeyType == "ssh-ed25519") { "Only ssh-ed25519 keys are supported (got $pubKeyType)" }
        val pub32 = pubBuf.readSshBytes()
        require(pub32.size == 32 && !pubBuf.hasRemaining()) { "Invalid ssh-ed25519 public key length" }

        val privSection = buf.readSshBytes()
        require(!buf.hasRemaining()) { "Unexpected trailing data in OpenSSH key" }
        require(privSection.isNotEmpty() && privSection.size % 8 == 0) { "Invalid OpenSSH private key block alignment" }

        val privBuf = ByteBuffer.wrap(privSection).order(ByteOrder.BIG_ENDIAN)
        val check1 = privBuf.int
        val check2 = privBuf.int
        require(check1 == check2) { "OpenSSH private key checkint mismatch (corrupted or encrypted key)" }

        val privKeyType = privBuf.readSshString()
        require(privKeyType == "ssh-ed25519") { "Mismatched inner OpenSSH key type: $privKeyType" }
        val innerPub32 = privBuf.readSshBytes()
        require(innerPub32.contentEquals(pub32)) { "Inner public key does not match outer public key" }

        val priv64 = privBuf.readSshBytes()
        try {
            require(priv64.size == 64) { "Invalid Ed25519 secret key length" }
            require(priv64.copyOfRange(32, 64).contentEquals(pub32)) {
                "Ed25519 private key suffix does not match public key"
            }
        } finally {
            priv64.fill(0)
        }

        val comment = privBuf.readSshString()
        var expectedPad = 1
        while (privBuf.hasRemaining()) {
            val b = privBuf.get().toInt() and 0xFF
            require(b == expectedPad) { "Invalid OpenSSH private key padding" }
            expectedPad++
        }

        val sha256B64 = Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(pubBlob))
        val canonicalPem = buildString {
            appendLine(OPENSSH_PEM_BEGIN)
            Base64.getEncoder().encodeToString(decoded).chunked(70).forEach { appendLine(it) }
            appendLine(OPENSSH_PEM_END)
        }
        return ParsedEd25519Key(
            normalizedPem = canonicalPem,
            publicKeyBytes = pub32,
            publicKeyBlob = pubBlob,
            fingerprintSha256 = "SHA256:$sha256B64",
            comment = comment,
        )
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private class SshPayloadWriter {
        private val baos = ByteArrayOutputStream()
        private val dos = DataOutputStream(baos)

        fun size(): Int = baos.size()
        fun write(bytes: ByteArray) = dos.write(bytes)
        fun writeByte(v: Int) = dos.writeByte(v)
        fun writeInt(v: Int) = dos.writeInt(v)
        fun writeSshBytes(bytes: ByteArray) {
            dos.writeInt(bytes.size)
            dos.write(bytes)
        }
        fun writeSshString(value: String) = writeSshBytes(value.toByteArray(Charsets.UTF_8))
        fun toByteArray(): ByteArray {
            dos.flush()
            return baos.toByteArray()
        }
    }

    private inline fun buildSshPayload(block: SshPayloadWriter.() -> Unit): ByteArray =
        SshPayloadWriter().apply(block).toByteArray()

    private fun ByteBuffer.readUint32Int(): Int {
        require(remaining() >= 4) { "Unexpected EOF reading SSH uint32" }
        val v = int
        require(v in 0..(64 * 1024)) { "Oversized SSH field length: $v" }
        return v
    }

    private fun ByteBuffer.readSshBytes(): ByteArray {
        val len = readUint32Int()
        require(remaining() >= len) { "Unexpected EOF reading SSH byte string" }
        val out = ByteArray(len)
        get(out)
        return out
    }

    private fun ByteBuffer.readSshString(): String =
        String(readSshBytes(), Charsets.UTF_8)
}
