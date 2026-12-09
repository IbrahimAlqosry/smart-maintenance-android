// Checking a command before it runs (CLIENT-API.md §7): known key, valid Ed25519 signature, matching params hash,
// this installation, not expired. Same rules and reasons as the Flutter and web SDKs.
package io.github.ibrahimalqosry.smartmaintenance

import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64

class SmCheck(val ok: Boolean, val reason: String? = null, val params: Map<String, Any?> = emptyMap())

class SmVerifier {
    private class Key(val spki: ByteArray, val raw: ByteArray)

    private val keys = HashMap<String, Key>()
    val isEmpty: Boolean get() = synchronized(keys) { keys.isEmpty() }

    /** From `GET /keys`: `[{keyId, alg: "Ed25519", publicKey: base64 SPKI DER, use}]`. */
    fun load(list: List<Any?>) = synchronized(keys) {
        keys.clear()
        for (k in list.mapNotNull { it.asMap() }) {
            val id = k["keyId"].asStr() ?: continue
            val pk = k["publicKey"].asStr() ?: continue
            if (k["alg"] != "Ed25519") continue
            val der = try { Base64.getDecoder().decode(pk) } catch (_: IllegalArgumentException) { continue }
            if (der.size < 32) continue
            keys[id] = Key(der, der.copyOfRange(der.size - 32, der.size)) // SPKI: the key is the last 32 bytes
        }
    }

    fun check(c: Map<String, Any?>, installationId: String, now: Instant = Instant.now()): SmCheck {
        val key = synchronized(keys) { keys[c["keyId"]] } ?: return SmCheck(false, "UNKNOWN_KEY")
        val sig = try {
            Base64.getUrlDecoder().decode(c["signature"].toString().trimEnd('='))
        } catch (_: IllegalArgumentException) {
            return SmCheck(false, "BAD_SIGNATURE")
        }
        val message = canonical(c).toByteArray(Charsets.UTF_8)
        if (!Ed25519.verify(key.spki, key.raw, message, sig)) return SmCheck(false, "BAD_SIGNATURE")
        val paramsJson = c["paramsJson"]?.toString() ?: ""
        if (sha256Hex(paramsJson.toByteArray(Charsets.UTF_8)) != c["paramsHash"]) return SmCheck(false, "BAD_PARAMS_HASH")
        if (c["installationId"] != installationId) return SmCheck(false, "WRONG_INSTALLATION")
        val exp = try { Instant.parse(c["expiresAt"].toString()) } catch (_: Exception) { null }
        if (exp == null || !exp.isAfter(now)) return SmCheck(false, "EXPIRED")
        return try {
            val p = if (paramsJson.isEmpty()) emptyMap() else Json.parse(paramsJson).asMap()
            if (p == null) SmCheck(false, "BAD_PARAMS") else SmCheck(true, null, p)
        } catch (_: Exception) {
            SmCheck(false, "BAD_PARAMS")
        }
    }

    companion object {
        fun canonical(c: Map<String, Any?>): String = Json.stringify(
            listOf("commandId", "installationId", "sessionId", "type", "paramsHash", "issuedAt", "expiresAt", "nonce", "keyId")
                .map { c[it] },
        )
    }
}

fun sha256Hex(b: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(b).toHex()

/**
 * Ed25519 signature checking. Uses the platform's own (Java 15+, Android 13+) when it has one, otherwise the RFC 8032
 * reference algorithm below. Checking only: no secret key ever lives on the device.
 */
private val TWO: BigInteger = BigInteger.valueOf(2)

private const val HEX = "0123456789abcdef"

fun ByteArray.toHex(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) sb.append(HEX[(b.toInt() shr 4) and 15]).append(HEX[b.toInt() and 15])
    return sb.toString()
}

object Ed25519 {
    fun verify(spki: ByteArray, raw: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (raw.size != 32 || signature.size != 64) return false
        platform(spki, message, signature)?.let { return it }
        return verifyPure(raw, message, signature)
    }

    private var noPlatform = false

    private fun platform(spki: ByteArray, message: ByteArray, signature: ByteArray): Boolean? {
        if (noPlatform) return null
        return try {
            val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spki))
            val s = Signature.getInstance("Ed25519")
            s.initVerify(key)
            s.update(message)
            s.verify(signature)
        } catch (_: java.security.NoSuchAlgorithmException) {
            noPlatform = true
            null
        } catch (_: java.security.GeneralSecurityException) {
            false
        }
    }

    // ---- RFC 8032 §6 (reference verification), extended coordinates

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665).multiply(inv(BigInteger.valueOf(121666))).mod(P)
    private val SQRT_M1: BigInteger = TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val G: Array<BigInteger> by lazy {
        val y = BigInteger.valueOf(4).multiply(inv(BigInteger.valueOf(5))).mod(P)
        val x = recoverX(y, 0)!!
        arrayOf(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun inv(x: BigInteger) = x.modPow(P.subtract(TWO), P)

    private fun add(p: Array<BigInteger>, q: Array<BigInteger>): Array<BigInteger> {
        val a = p[1].subtract(p[0]).multiply(q[1].subtract(q[0])).mod(P)
        val b = p[1].add(p[0]).multiply(q[1].add(q[0])).mod(P)
        val c = TWO.multiply(p[3]).multiply(q[3]).multiply(D).mod(P)
        val d = TWO.multiply(p[2]).multiply(q[2]).mod(P)
        val e = b.subtract(a)
        val f = d.subtract(c)
        val g = d.add(c)
        val h = b.add(a)
        return arrayOf(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    private fun mul(s0: BigInteger, p0: Array<BigInteger>): Array<BigInteger> {
        var s = s0
        var p = p0
        var q = arrayOf(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
        while (s.signum() > 0) {
            if (s.testBit(0)) q = add(q, p)
            p = add(p, p)
            s = s.shiftRight(1)
        }
        return q
    }

    private fun equal(p: Array<BigInteger>, q: Array<BigInteger>): Boolean =
        p[0].multiply(q[2]).subtract(q[0].multiply(p[2])).mod(P).signum() == 0 &&
            p[1].multiply(q[2]).subtract(q[1].multiply(p[2])).mod(P).signum() == 0

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        if (y >= P) return null
        val x2 = y.multiply(y).subtract(BigInteger.ONE).multiply(inv(D.multiply(y).multiply(y).add(BigInteger.ONE))).mod(P)
        if (x2.signum() == 0) return if (sign == 1) null else BigInteger.ZERO
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) x = x.multiply(SQRT_M1).mod(P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) return null
        if ((if (x.testBit(0)) 1 else 0) != sign) x = P.subtract(x)
        return x
    }

    private fun littleEndian(b: ByteArray): BigInteger = BigInteger(1, b.reversedArray())

    private fun decompress(s: ByteArray): Array<BigInteger>? {
        var y = littleEndian(s)
        val sign = if (y.testBit(255)) 1 else 0
        y = y.clearBit(255)
        val x = recoverX(y, sign) ?: return null
        return arrayOf(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    fun verifyPure(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val a = decompress(publicKey) ?: return false
        val rs = signature.copyOfRange(0, 32)
        val r = decompress(rs) ?: return false
        val s = littleEndian(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val md = MessageDigest.getInstance("SHA-512")
        md.update(rs)
        md.update(publicKey)
        md.update(message)
        val h = littleEndian(md.digest()).mod(L)
        return equal(mul(s, G), add(r, mul(h, a)))
    }
}
