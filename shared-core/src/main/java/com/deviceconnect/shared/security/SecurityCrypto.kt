package com.deviceconnect.shared.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object SecurityCrypto {
    private val random = SecureRandom()
    private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256
    private const val PAIRING_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun hashPassword(password: String): String {
        val salt = ByteArray(16)
        random.nextBytes(salt)
        val derived = pbkdf2(password.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        return "pbkdf2$$PBKDF2_ITERATIONS$${salt.toHex()}$${derived.toHex()}"
    }

    fun verifyPassword(password: String, storedHash: String?): Boolean {
        if (storedHash.isNullOrBlank()) return false
        val parts = storedHash.split("$")
        if (parts.size != 4 || parts[0] != "pbkdf2") return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val salt = parts[2].hexToBytes() ?: return false
        val expected = parts[3].hexToBytes() ?: return false
        val actual = pbkdf2(password.toCharArray(), salt, iterations, expected.size * 8)
        return MessageDigest.isEqual(actual, expected)
    }

    fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.toHex()
    }

    fun generateToken(bytes: Int = 32): String {
        val buf = ByteArray(bytes)
        random.nextBytes(buf)
        return buf.toHex()
    }

    fun generateId(prefix: String): String {
        val buf = ByteArray(6)
        random.nextBytes(buf)
        return "${prefix}_${buf.toHex()}"
    }

    fun generatePairingCode(): String {
        val sb = StringBuilder(8)
        repeat(8) {
            sb.append(PAIRING_ALPHABET[random.nextInt(PAIRING_ALPHABET.length)])
        }
        return "${sb.substring(0, 4)}-${sb.substring(4, 8)}"
    }

    fun normalizePairingCode(raw: String?): String {
        return raw.orEmpty().uppercase().replace(Regex("[^A-Z0-9]"), "")
    }

    private fun pbkdf2(chars: CharArray, salt: ByteArray, iterations: Int, keyBits: Int): ByteArray {
        val spec = PBEKeySpec(chars, salt, iterations, keyBits)
        return SecretKeyFactory.getInstance(PBKDF2_ALGO).generateSecret(spec).encoded
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray? {
        if (length % 2 != 0) return null
        return try {
            ByteArray(length / 2) { i ->
                substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } catch (_: Exception) {
            null
        }
    }
}
