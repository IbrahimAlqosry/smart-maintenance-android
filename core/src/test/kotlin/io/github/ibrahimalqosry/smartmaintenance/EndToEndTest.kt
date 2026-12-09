package io.github.ibrahimalqosry.smartmaintenance

import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Against a real server. Runs only with SM_SERVER (for example http://localhost:5380/api/sm) and SM_APP_KEY (an smk_
 * key of an app whose team has the customer ACME). Here the test plays the app's backend too: in a real app the app
 * key stays on your server and only the 15-minute enrolment token reaches the phone.
 */
class EndToEndTest {
    private val server = System.getenv("SM_SERVER")
    private val appKey = System.getenv("SM_APP_KEY")
    private var sm: SmartMaintenance? = null

    @AfterTest
    fun done() {
        sm?.close()
    }

    @Test
    fun `enrol, report, heartbeat, ask for help and stop`() {
        if (server.isNullOrBlank() || appKey.isNullOrBlank()) {
            println("SKIPPED: set SM_SERVER and SM_APP_KEY to run against a server")
            return
        }
        val backend = SmApi(server)
        val enrol = SmEnrol {
            backend.post("enroll_token", mapOf("tenantCode" to "ACME"), headers = mapOf("X-SM-App-Key" to appKey))["token"] as String
        }
        val s = SmartMaintenance.start(
            SmConfig(server, "android", enrol, version = "9.0.0", build = "90", captureUncaught = false),
            SmStore(JdbcSql()), SmMemorySecrets(),
        )!!
        sm = s
        SmartMaintenance.capture(IllegalStateException("Kotlin SDK end-to-end"), module = "e2e", operation = "kotlin_test", errorCode = "KT_E2E")
        SmartMaintenance.trackBusinessEvent("kotlin_post", module = "e2e", errorCode = "KT_BIZ", message = "rejected")
        s.flush().get(30, TimeUnit.SECONDS)
        val end = System.currentTimeMillis() + 30_000
        while (s.store.queueSize().first > 0 && System.currentTimeMillis() < end) {
            Thread.sleep(500)
            s.flush().get(30, TimeUnit.SECONDS)
        }
        assertEquals(0L, s.store.queueSize().first, "all events accepted")
        s.heartbeat().get(30, TimeUnit.SECONDS)
        assertTrue(s.sendingEnabled)
        val help = s.requestHelp(listOf("health.read", "logs.read"), 15).get(30, TimeUnit.SECONDS)
        assertTrue(Regex("^\\d{8}$").matches(help.code?.filter { it.isDigit() } ?: ""), "an 8-digit code, got ${help.code}")
        s.stop().get(30, TimeUnit.SECONDS)
        assertEquals("revoked", s.session?.state)
        println("END-TO-END OK installation=${s.installationId}")
    }
}
