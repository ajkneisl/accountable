package auth

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Time-based one-time passwords (RFC 6238) as authenticator apps make them: HMAC-SHA1, six digits,
 * a new code every 30 seconds.
 */
object Totp {
    private const val STEP_SECONDS = 30L
    private const val DIGITS = 6
    private const val ISSUER = "Beacc"

    /** How many steps either side of now a code is accepted from, for clocks that drift. */
    private const val DRIFT_STEPS = 1

    private val random = SecureRandom()

    /** A new random secret, Base32 as authenticator apps take it. */
    fun newSecret(): String = Base32.encode(ByteArray(20).also(random::nextBytes))

    /** The `otpauth://` link a QR code carries to add [secret] to an authenticator app. */
    fun uri(secret: String, account: String): String {
        val label = enc("$ISSUER:$account")
        return "otpauth://totp/$label?secret=$secret&issuer=${enc(ISSUER)}" +
            "&algorithm=SHA1&digits=$DIGITS&period=$STEP_SECONDS"
    }

    /** The code for [key] at time step [step]. */
    internal fun code(key: ByteArray, step: Long): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array())
        val offset = hash.last().toInt() and 0x0f
        val binary =
            ((hash[offset].toInt() and 0x7f) shl 24) or
                ((hash[offset + 1].toInt() and 0xff) shl 16) or
                ((hash[offset + 2].toInt() and 0xff) shl 8) or
                (hash[offset + 3].toInt() and 0xff)
        return (binary % 1_000_000).toString().padStart(DIGITS, '0')
    }

    /**
     * The time step [code] is right for, within [DRIFT_STEPS] of [nowMs], or null if it isn't
     * right. Spaces in [code] are ignored, since apps show it as "123 456".
     */
    fun matchingStep(secret: String, code: String, nowMs: Long): Long? {
        val digits = code.filterNot(Char::isWhitespace)
        if (digits.length != DIGITS || !digits.all(Char::isDigit)) return null
        val key = Base32.decode(secret)
        val now = nowMs / 1000 / STEP_SECONDS
        return (-DRIFT_STEPS..DRIFT_STEPS)
            .map { now + it }
            .firstOrNull {
                MessageDigest.isEqual(code(key, it).toByteArray(), digits.toByteArray())
            }
    }

    private fun enc(s: String) = URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20")
}

/** RFC 4648 Base32 without padding, the form authenticator apps take secrets in. */
internal object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                out.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }

    fun decode(text: String): ByteArray {
        val clean = text.uppercase().filter { it != '=' && !it.isWhitespace() }
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in clean) {
            val v = ALPHABET.indexOf(c)
            require(v >= 0) { "not Base32" }
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}
