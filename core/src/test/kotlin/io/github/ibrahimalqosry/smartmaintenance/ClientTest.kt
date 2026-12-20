package io.github.ibrahimalqosry.smartmaintenance

import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** The client against a fake server: enrolment, sending, offline, re-enrolment, the kill switch and commands. */
class ClientTest {
    class Call(val action: String, val auth: String?, val body: Map<String, Any?>)

    /** Answers by action; a handler returns (status, body) or throws IOException for "offline". */
    class Fake(val handle: (Call) -> Pair<Int, Map<String, Any?>>) : SmHttp {
        val calls = CopyOnWriteArrayList<Call>()
        override fun send(method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Int): Triple<Int, String, String?> {
            val c = Call(url.substringAfterLast('/'), headers["Authorization"], body?.let { Json.parseObject(it) } ?: emptyMap())
            calls.add(c)
            val (status, out) = handle(c)
            return Triple(status, Json.stringify(out), null)
        }
        fun of(action: String) = calls.filter { it.action == action }
    }

    private var sm: SmartMaintenance? = null

    @AfterTest
    fun done() {
        sm?.close()
    }

    private fun start(fake: Fake, secrets: SmSecrets = SmMemorySecrets(), enrol: SmEnrol = SmEnrol { "smb_boot" }, caps: List<String> = listOf("GET_APP_HEALTH", "GET_LOGS")): SmartMaintenance {
        val s = SmartMaintenance.start(
            SmConfig("https://x.test/api/sm/", "android", enrol, version = "1.2.3", capabilities = caps, captureUncaught = false),
            SmStore(JdbcSql()), secrets, fake,
        ) ?: fail("did not start")
        sm = s
        return s
    }

    private val register: (Call) -> Pair<Int, Map<String, Any?>> = { 200 to mapOf("token" to "smi_tok1", "expiresAt" to "2099-01-01T00:00:00Z", "config" to mapOf("enabled" to true)) }

    private fun accept(c: Call): Pair<Int, Map<String, Any?>> =
        200 to mapOf("accepted" to c.body["events"].asList()!!.map { it.asMap()!!["eventId"] }, "duplicates" to emptyList<Any>(), "rejected" to emptyList<Any>())

    private fun until(what: String, seconds: Int = 15, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            if (ok()) return
            Thread.sleep(50)
        }
        fail("Timed out waiting for: $what")
    }

    @Test
    fun `the device and the signed-in user go with register, heartbeat and errors, and clearUser sends null`() {
        val fake = Fake { c ->
            when (c.action) {
                "register" -> register(c)
                "events" -> accept(c)
                else -> 200 to mapOf("session" to null)
            }
        }
        val s = SmartMaintenance.start(
            SmConfig("https://x.test/api/sm/", "android", SmEnrol { "smb_boot" }, captureUncaught = false, deviceName = "Front desk tablet", serial = "POS-00417", deviceDetails = mapOf("branch" to "Aden")),
            SmStore(JdbcSql()), SmMemorySecrets(), fake,
            mapOf("name" to "Galaxy Tab", "manufacturer" to "Samsung", "model" to "SM-T505", "os" to "Android", "osVersion" to "14"),
        ) ?: fail("did not start")
        sm = s
        SmartMaintenance.setUser("42", "Mona Adel", mapOf("role" to "Cashier"))
        s.heartbeat().get(5, TimeUnit.SECONDS)
        until("heartbeat with the user") { fake.of("heartbeat").any { it.body["user"] != null } }
        val reg = fake.of("register").single()
        assertEquals(mapOf("name" to "Front desk tablet", "manufacturer" to "Samsung", "model" to "SM-T505", "os" to "Android", "osVersion" to "14", "serial" to "POS-00417", "details" to mapOf("branch" to "Aden")), reg.body["device"], "the app's name and serial win")
        assertEquals(mapOf("id" to "42", "name" to "Mona Adel", "details" to mapOf("role" to "Cashier")), fake.of("heartbeat").last().body["user"])
        SmartMaintenance.trackBusinessEvent("close_shift", errorCode = "DRAWER_MISMATCH")
        s.flush().get(5, TimeUnit.SECONDS)
        until("event sent") { fake.of("events").isNotEmpty() }
        assertEquals(mapOf("id" to "42", "name" to "Mona Adel", "details" to mapOf("role" to "Cashier")), fake.of("events").last().body["events"].asList()!!.single().asMap()!!["user"])
        SmartMaintenance.clearUser()
        until("heartbeat after sign-out") { fake.of("heartbeat").last().body.let { it.containsKey("user") && it["user"] == null } }
        SmartMaintenance.trackBusinessEvent("close_shift", errorCode = "DRAWER_MISMATCH")
        s.flush().get(5, TimeUnit.SECONDS)
        until("second event sent") { fake.of("events").size >= 2 }
        assertTrue(!fake.of("events").last().body["events"].asList()!!.single().asMap()!!.containsKey("user"))
    }

    @Test
    fun `enrols once, sends events and empties the queue`() {
        val fake = Fake { c ->
            when (c.action) {
                "register" -> register(c)
                "events" -> accept(c)
                else -> 200 to emptyMap()
            }
        }
        val s = start(fake)
        SmartMaintenance.capture(IllegalStateException("boom with smk_abcdefghijklmnop"), module = "sales", context = mapOf("password" to "x", "n" to 2))
        SmartMaintenance.trackBusinessEvent("post_invoice", errorCode = "E1")
        s.flush().get(5, TimeUnit.SECONDS)
        // track() queues on the SDK thread; flush runs after it
        until("queue emptied") { s.store.queueSize().first == 0L && fake.of("events").isNotEmpty() }
        val reg = fake.of("register").single()
        assertEquals("Bearer smb_boot", reg.auth)
        assertEquals("android-$SDK_VERSION", reg.body["sdkVersion"])
        assertEquals(s.installationId, reg.body["installationId"])
        val sent = fake.of("events").flatMap { it.body["events"].asList()!! }.map { it.asMap()!! }
        assertTrue(fake.of("events").all { it.auth == "Bearer smi_tok1" })
        val err = sent.first { it["type"] == "error" }
        assertTrue((err["message"] as String).contains("[redacted]"), "secret value removed")
        assertEquals("[redacted]", err["context"].asMap()!!["password"])
        assertEquals("business_error", sent.first { it["operation"] == "post_invoice" }["type"])
    }

    @Test
    fun `the steps before an error go with it (the last 50, cleaned), not with plain logs`() {
        val fake = Fake { c -> if (c.action == "register") register(c) else accept(c) }
        val s = start(fake)
        repeat(60) { SmartMaintenance.step("old $it") }
        SmartMaintenance.step("Invoices", type = "screen")
        SmartMaintenance.step("Post invoice", type = "tap", data = mapOf("invoice" to "INV-7", "password" to "x"))
        SmartMaintenance.log("POST /api/invoices failed with Bearer abc.def-ghi_jkl", level = "error")
        SmartMaintenance.capture(IllegalStateException("tax rate missing"))
        s.track("log", message = "just a log line")
        s.flush().get(5, TimeUnit.SECONDS)
        until("sent") { fake.of("events").flatMap { it.body["events"].asList()!! }.size >= 2 }
        val sent = fake.of("events").flatMap { it.body["events"].asList()!! }.map { it.asMap()!! }
        val steps = sent.first { it["type"] == "error" }["breadcrumbs"].asList()!!.map { it.asMap()!! }
        assertEquals(50, steps.size)
        assertEquals("old 13", steps.first()["message"])
        val (screen, tap, log) = steps.takeLast(3)
        assertEquals(listOf("screen", "Invoices"), listOf(screen["type"], screen["message"]))
        assertEquals("[redacted]", tap["data"].asMap()!!["password"])
        assertEquals("INV-7", tap["data"].asMap()!!["invoice"])
        assertEquals("log", log["type"])
        assertTrue(!(log["message"] as String).contains("abc.def"), "secret removed from the step")
        assertEquals(null, sent.first { it["type"] == "log" }["breadcrumbs"])
    }

    @Test
    fun `offline keeps everything queued`() {
        val fake = Fake { c -> if (c.action == "register") register(c) else throw IOException("no network") }
        val s = start(fake)
        repeat(3) { s.track("error", message = "e$it") }
        s.flush().get(5, TimeUnit.SECONDS)
        until("3 queued") { s.store.queueSize().first == 3L }
        s.flush().get(5, TimeUnit.SECONDS)
        assertEquals(3L, s.store.queueSize().first)
    }

    @Test
    fun `without an enrolment token nothing is sent and nothing is lost`() {
        val fake = Fake { c -> 200 to emptyMap() }
        val s = start(fake, enrol = { null })
        s.track("error", message = "e")
        s.flush().get(5, TimeUnit.SECONDS)
        s.flush().get(5, TimeUnit.SECONDS)
        assertEquals(1L, s.store.queueSize().first)
        assertTrue(fake.calls.none { it.action == "events" || it.action == "register" })
    }

    @Test
    fun `a revoked token enrols again once`() {
        var n = 0
        val fake = Fake { c ->
            when (c.action) {
                "register" -> { n++; 200 to mapOf("token" to "smi_tok$n", "expiresAt" to "2099-01-01T00:00:00Z") }
                "events" -> if (c.auth == "Bearer smi_old") 401 to mapOf("code" to "UNAUTHORIZED", "error" to "revoked") else accept(c)
                else -> 200 to emptyMap()
            }
        }
        val secrets = SmMemorySecrets().apply { write("token", "smi_old"); write("tokenExpires", "2099-01-01T00:00:00Z") }
        val s = start(fake, secrets)
        s.track("error", message = "e")
        s.flush().get(5, TimeUnit.SECONDS)
        until("sent with the new token") { s.store.queueSize().first == 0L }
        assertEquals(1, fake.of("register").size)
        assertEquals("smi_tok1", secrets.read("token"))
    }

    @Test
    fun `the kill switch stops sending`() {
        val fake = Fake { c ->
            when (c.action) {
                "register" -> register(c)
                "heartbeat" -> 200 to mapOf("config" to mapOf("enabled" to false))
                else -> accept(c)
            }
        }
        val s = start(fake)
        s.heartbeat().get(5, TimeUnit.SECONDS)
        assertTrue(!s.sendingEnabled)
        s.track("error", message = "e")
        until("queued") { s.store.queueSize().first == 1L }
        s.flush().get(5, TimeUnit.SECONDS)
        assertTrue(fake.of("events").isEmpty())
        assertEquals(1L, s.store.queueSize().first)
    }

    @Test
    fun `screen sharing sends pictures only while support watches and the screen changed, and plays inputs only with control`() {
        var watching = false
        var inputs: List<Map<String, Any?>> = emptyList()
        var scopes = listOf("screen.view", "screen.control")
        val fake = Fake { c ->
            when (c.action) {
                "register" -> register(c)
                "heartbeat" -> 200 to mapOf("session" to "s1")
                "session_get" -> 200 to mapOf("session" to mapOf("id" to "s1", "state" to "active", "scopes" to scopes, "minutes" to 30))
                "commands" -> 200 to mapOf("commands" to emptyList<Any>())
                "screen" -> 200 to mapOf("watching" to watching, "control" to true, "inputs" to inputs.also { inputs = emptyList() }, "state" to "active")
                else -> 200 to emptyMap()
            }
        }
        val s = start(fake, caps = listOf("GET_APP_HEALTH", "SCREEN_VIEW", "SCREEN_CONTROL"))
        assertEquals(listOf("GET_APP_HEALTH"), s.capabilities, "no screen sharing without a host")
        var picture = "AAAA"
        val played = CopyOnWriteArrayList<Map<String, Any?>>()
        val banner = CopyOnWriteArrayList<String>()
        s.screenHost = object : SmScreenHost {
            override fun capture(maxWidth: Int) = SmFrame(picture, "image/png", maxWidth, 780)
            override fun play(input: Map<String, Any?>) { played.add(input) }
            override fun status(watching: Boolean, control: Boolean, onStop: Runnable) { banner.add("$watching/$control") }
        }
        assertEquals(listOf("GET_APP_HEALTH", "SCREEN_VIEW", "SCREEN_CONTROL"), s.capabilities)
        s.heartbeat().get(5, TimeUnit.SECONDS)
        until("asked whether anyone watches") { fake.of("screen").isNotEmpty() }
        assertTrue(fake.of("screen").none { it.body.containsKey("frame") }, "no picture while nobody watches")
        watching = true
        until("a picture") { fake.of("screen").any { it.body["frame"] == "AAAA" } }
        Thread.sleep(1600)
        assertEquals(1, fake.of("screen").count { it.body.containsKey("frame") }, "the same screen isn't sent again")
        assertTrue("true/true" in banner)
        picture = "BBBB"
        inputs = listOf(mapOf("t" to "tap", "x" to 0.5, "y" to 0.5))
        until("the new picture and the tap") { fake.of("screen").any { it.body["frame"] == "BBBB" } && played.isNotEmpty() }
        assertEquals("tap", played[0]["t"])
        // The user allowed watching only: inputs are not played even if the server sent some
        scopes = listOf("screen.view")
        s.heartbeat().get(5, TimeUnit.SECONDS)
        until("the new scopes") { s.session?.scopes == listOf("screen.view") }
        inputs = listOf(mapOf("t" to "key", "key" to "back"))
        until("asked again") { inputs.isEmpty() }
        Thread.sleep(800)
        assertEquals(1, played.size)
        assertTrue("true/false" in banner)
    }

    @Test
    fun `Stop sharing ends only the sharing, the session keeps running and the bar says so`() {
        var scopes = listOf("screen.view", "screen.control", "health.read")
        val fake = Fake { c ->
            when (c.action) {
                "register" -> register(c)
                "heartbeat" -> 200 to mapOf("session" to "s1")
                "session_get" -> 200 to mapOf("session" to mapOf("id" to "s1", "state" to "active", "scopes" to scopes, "minutes" to 30))
                "commands" -> 200 to mapOf("commands" to emptyList<Any>())
                "screen" -> 200 to mapOf("watching" to true, "control" to true, "inputs" to emptyList<Any>(), "state" to "active")
                "screen_stop" -> { scopes = listOf("health.read"); 200 to mapOf("session" to mapOf("id" to "s1", "state" to "active", "scopes" to scopes, "minutes" to 30)) }
                else -> 200 to emptyMap()
            }
        }
        val s = start(fake, caps = listOf("GET_APP_HEALTH", "SCREEN_VIEW", "SCREEN_CONTROL"))
        val bar = CopyOnWriteArrayList<String>()
        var stopSharing: Runnable? = null
        s.screenHost = object : SmScreenHost {
            override fun capture(maxWidth: Int) = SmFrame("AAAA", "image/png", maxWidth, 780)
            override fun play(input: Map<String, Any?>) {}
            override fun status(watching: Boolean, control: Boolean, onStop: Runnable) {}
            override fun session(session: Boolean, sharing: Boolean, control: Boolean, onStopSharing: Runnable, onEnd: Runnable) {
                bar.add("$session/$sharing"); stopSharing = onStopSharing
            }
        }
        s.heartbeat().get(5, TimeUnit.SECONDS)
        until("the bar shows the sharing") { "true/true" in bar }
        stopSharing!!.run() // the user taps Stop sharing
        until("stopped") { fake.of("screen_stop").isNotEmpty() && s.session?.scopes == listOf("health.read") }
        until("the bar shows the session alone") { bar.last() == "true/false" }
        assertEquals("active", s.session?.state, "the session keeps running")
        assertTrue(fake.of("session_revoke").isEmpty(), "the session isn't ended")
        s.stop().get(5, TimeUnit.SECONDS) // End session
        assertEquals(1, fake.of("session_revoke").size)
        until("the bar goes") { bar.last() == "false/false" }
    }

    @Test
    fun `signed commands run once in an active session and bad ones are refused with a reason`() {
        val vectors = Json.parseObject(testVectors().readText())
        val cases = vectors["cases"].asList()!!.map { it.asMap()!! }
        val cmd = { name: String -> cases.first { it["name"] == name }["command"].asMap()!! }
        val sessionId = cmd("valid")["sessionId"] as String
        var served = false
        val fake = Fake { c ->
            when (c.action) {
                "register" -> register(c)
                "heartbeat" -> 200 to mapOf("session" to sessionId)
                "session_get" -> 200 to mapOf("session" to mapOf("id" to sessionId, "state" to "active", "scopes" to listOf("logs.read"), "minutes" to 30, "operator" to mapOf("name" to "Ann")))
                "commands" -> 200 to mapOf("commands" to if (served) emptyList() else listOf(cmd("valid"), cmd("expired"), cmd("type changed after signing")).also { served = true })
                "keys" -> 200 to mapOf("keys" to vectors["keys"])
                else -> 200 to emptyMap()
            }
        }
        val secrets = SmMemorySecrets().apply { write("installationId", vectors["installationId"] as String) }
        val s = start(fake, secrets)
        val seen = CopyOnWriteArrayList<SmSession?>()
        s.addSessionListener { seen.add(it) }
        SmartMaintenance.log("hello from the app", level = "error") // the signed command asks for error lines
        s.heartbeat().get(5, TimeUnit.SECONDS)
        until("3 results") { fake.of("command_result").size >= 3 }
        val results = fake.of("command_result").associate { it.body["commandId"] to it.body }
        assertEquals("succeeded", results["c1"]!!["status"])
        val logs = results["c1"]!!["result"].asMap()!!["logs"].asList()!!
        assertTrue(logs.any { it.asMap()!!["message"] == "hello from the app" })
        assertEquals("EXPIRED", results["c6"]!!["resultCode"])
        assertEquals("BAD_SIGNATURE", results["c3"]!!["resultCode"])
        assertEquals(listOf("c1"), fake.of("command_ack").map { it.body["commandId"] })
        assertTrue(seen.any { it?.state == "active" && it.operatorName == "Ann" })
        // Delivered again: never run twice
        served = false
        s.pollCommands().get(10, TimeUnit.SECONDS)
        assertEquals(1, fake.of("command_ack").size)
    }

    @Test
    fun `help request then stop`() {
        val fake = Fake { c ->
            when (c.action) {
                "register" -> register(c)
                "session_request" -> 200 to mapOf("sessionId" to "s1", "code" to "12345678", "scopes" to c.body["scopes"], "minutes" to 30, "codeExpiresAt" to "2099-01-01T00:00:00Z")
                "session_get" -> 200 to mapOf("session" to mapOf("id" to "s1", "state" to "requested", "scopes" to listOf("health.read"), "minutes" to 30))
                else -> 200 to emptyMap()
            }
        }
        val s = start(fake)
        val r = s.requestHelp(listOf("health.read"), 30).get(5, TimeUnit.SECONDS)
        assertEquals("12345678", r.code)
        assertEquals("12345678", s.session!!.code)
        s.stop().get(5, TimeUnit.SECONDS)
        assertEquals("revoked", s.session!!.state)
        assertEquals("s1", fake.of("session_revoke").single().body["sessionId"])
    }
}
