package io.github.ibrahimalqosry.smartmaintenance

import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The shared test vectors: testvectors/ in the SDK's own repo, sdk/testvectors in QosriStudio's. */
fun testVectors(): File = listOf("../testvectors/commands.json", "../../testvectors/commands.json").map(::File).first { it.exists() }

/** The shared vectors in sdk/testvectors were signed by the same code as the server (make.mjs). */
class VerifyTest {
    private val vectors = Json.parseObject(testVectors().readText(Charsets.UTF_8))
    private val inst = vectors["installationId"] as String

    @Test
    fun `every vector gets the expected answer`() {
        val v = SmVerifier().apply { load(vectors["keys"].asList()!!) }
        for (c in vectors["cases"].asList()!!.map { it.asMap()!! }) {
            val r = v.check(c["command"].asMap()!!, inst)
            val name = c["name"]
            if (c["ok"] == true) {
                assertTrue(r.ok, "$name: ${r.reason}")
                assertEquals(c["params"], r.params, "$name params")
            } else {
                assertFalse(r.ok, "$name should fail")
                assertEquals(c["reason"], r.reason, "$name")
            }
        }
    }

    @Test
    fun `the pure Ed25519 path agrees with the platform`() {
        val key = Base64.getDecoder().decode(vectors["keys"].asList()!![0].asMap()!!["publicKey"] as String)
        val raw = key.copyOfRange(key.size - 32, key.size)
        val ok = vectors["cases"].asList()!!.map { it.asMap()!! }.first { it["name"] == "valid" }["command"].asMap()!!
        val sig = Base64.getUrlDecoder().decode(ok["signature"] as String)
        val msg = SmVerifier.canonical(ok).toByteArray()
        assertTrue(Ed25519.verifyPure(raw, msg, sig))
        assertFalse(Ed25519.verifyPure(raw, msg + 1, sig))
        assertFalse(Ed25519.verifyPure(raw, msg, sig.copyOf().also { it[5] = (it[5] + 1).toByte() }))
        // s ≥ L must be refused (malleability)
        assertFalse(Ed25519.verifyPure(raw, msg, sig.copyOf().also { it[63] = 0xff.toByte() }))
    }

    @Test
    fun `RFC 8032 test 2`() {
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val pk = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
        val sig = hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00")
        assertTrue(Ed25519.verifyPure(pk, hex("72"), sig))
        assertFalse(Ed25519.verifyPure(pk, hex("73"), sig))
    }
}
