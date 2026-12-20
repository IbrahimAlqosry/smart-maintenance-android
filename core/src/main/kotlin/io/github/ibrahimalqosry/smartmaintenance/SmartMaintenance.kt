// SmartMaintenance: identity, error capture, the queue and its sending, heartbeat, help sessions and commands.
//
// Rule this file keeps: nothing here may stop or slow down the app. Every public call returns at once or fails quietly;
// all network work happens on one background thread, with backoff. Same protocol as the Flutter SDK.
package io.github.ibrahimalqosry.smartmaintenance

import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

private val rnd = SecureRandom()
private val STEP_TYPES = setOf("screen", "tap", "http", "log", "state", "custom")
private val WITH_STEPS = setOf("crash", "error", "business_error")

fun newUuid(): String {
    val b = ByteArray(16).also(rnd::nextBytes)
    b[6] = ((b[6].toInt() and 0x0f) or 0x40).toByte()
    b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
    val h = b.toHex()
    return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}"
}

private val secretKey = Regex("pass|secret|token|auth|cookie|session|card|iban|cvv|pin\\b|otp|api[_-]?key", RegexOption.IGNORE_CASE)
private val secretValue = Regex("(bearer\\s+[\\w\\-.~+/]+=*|eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|sm[kbi]_[\\w-]{10,})", RegexOption.IGNORE_CASE)

/** Cleans before anything leaves the device (the server cleans again, but we don't rely on it). */
fun cleanForSending(v: Any?, depth: Int = 0): Any? = when {
    v == null || v is Number || v is Boolean -> v
    v is String -> (if (v.length > 1000) v.substring(0, 1000) else v).replace(secretValue, "[redacted]")
    depth >= 3 -> "[…]"
    v is Map<*, *> -> {
        val out = LinkedHashMap<String, Any?>()
        for ((k, x) in v.entries.take(50)) {
            val key = k.toString()
            out[key] = if (secretKey.containsMatchIn(key)) "[redacted]" else cleanForSending(x, depth + 1)
        }
        out
    }
    v is Iterable<*> -> v.take(20).map { cleanForSending(it, depth + 1) }
    v is Array<*> -> v.take(20).map { cleanForSending(it, depth + 1) }
    else -> cleanForSending(v.toString(), depth)
}

class SmartMaintenance private constructor(
    val config: SmConfig,
    private val api: SmApi,
    val store: SmStore,
    private val secrets: SmSecrets,
) {
    companion object {
        @Volatile
        private var current: SmartMaintenance? = null

        /** The running instance, or null if [start] wasn't called or failed. */
        @JvmStatic
        val instance: SmartMaintenance? get() = current

        /**
         * Starts the SDK. Never throws and never blocks the app for long: on any problem it returns null and the app
         * carries on. On Android, call `SmartMaintenanceAndroid.start(context, config)` instead, which provides the
         * store and the secrets.
         */
        @JvmStatic
        @JvmOverloads
        fun start(
            config: SmConfig, store: SmStore, secrets: SmSecrets, http: SmHttp = UrlConnectionHttp,
            /** What the platform layer knows about the device (Android: maker, model, system); default: this JVM's host. */
            device: Map<String, String> = jvmDevice(),
        ): SmartMaintenance? {
            current?.let { return it }
            return try {
                val sm = SmartMaintenance(config, SmApi(config.baseUrl, http), store, secrets)
                sm.deviceFacts = device
                sm.begin()
                current = sm
                sm
            } catch (e: Exception) {
                System.err.println("Smart Maintenance did not start: $e")
                null
            }
        }

        /** Reports an error. Returns at once; it is queued locally and sent in the background. */
        @JvmStatic
        @JvmOverloads
        fun capture(
            error: Throwable,
            module: String? = null,
            operation: String? = null,
            errorCode: String? = null,
            businessImpact: String = "none",
            type: String = "error",
            severity: String? = null,
            context: Map<String, Any?>? = null,
            traceId: String? = null,
        ) {
            current?.track(
                type, error.toString(), error.stackTraceToString(), module, operation, errorCode, businessImpact,
                severity ?: if (type == "crash") "fatal" else "error", context, traceId,
            )
        }

        /** A business operation that failed without an exception (a rejected invoice, a blocked posting…). */
        @JvmStatic
        @JvmOverloads
        fun trackBusinessEvent(
            operation: String,
            module: String? = null,
            errorCode: String? = null,
            message: String? = null,
            businessImpact: String = "blocking",
            severity: String = "error",
            context: Map<String, Any?>? = null,
        ) {
            current?.track("business_error", message, null, module, operation, errorCode, businessImpact, severity, context, null)
        }

        /** A line for the local log (read by support only with GET_LOGS and the user's consent). Also a step. */
        @JvmStatic
        @JvmOverloads
        fun log(message: String, level: String = "info") {
            val sm = current ?: return
            sm.addStep("log", message, if (level == "info") null else mapOf("level" to level))
            sm.exec.execute { quietly { sm.store.log(level, message.replace(secretValue, "[redacted]")) } }
        }

        /**
         * A step in the app (a screen opened, a button tapped, a request made…). The last 50 go with each error, so
         * support sees what the user did before it. Type: screen, tap, http, log, state or custom. No personal data.
         */
        @JvmStatic
        @JvmOverloads
        fun step(message: String, type: String = "custom", data: Map<String, Any?>? = null) {
            current?.addStep(type, message, data)
        }

        /**
         * The user signed in to your app, as support should see them in Care: your own id and a display name. Call it
         * after sign-in (and when another user signs in on a shared device); errors from then on carry this user.
         * [details] is optional: more that support should see, like `mapOf("role" to "Cashier")` (up to 12 short
         * texts, never secrets).
         */
        @JvmStatic
        @JvmOverloads
        fun setUser(id: String?, name: String? = null, details: Map<String, String>? = null) {
            val u = buildMap<String, Any?> {
                id?.let { put("id", it) }; name?.let { put("name", it) }
                details?.takeIf { it.isNotEmpty() }?.let { put("details", LinkedHashMap(it)) }
            }
            current?.userChanged(u.ifEmpty { null })
        }

        /** After sign-out: errors no longer carry a user. */
        @JvmStatic
        fun clearUser() { current?.userChanged(null) }

        /** A server or desktop JVM: the host's name and system. */
        fun jvmDevice(): Map<String, String> = buildMap {
            runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()?.takeIf { it.isNotBlank() }?.let { put("name", it) }
            System.getProperty("os.name")?.let { put("os", it) }
            System.getProperty("os.version")?.let { put("osVersion", it) }
        }

        private inline fun quietly(body: () -> Unit) {
            try { body() } catch (e: Exception) { System.err.println("Smart Maintenance: $e") }
        }
    }

    /** Everything the SDK does happens on this one thread, in order. */
    private val exec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "smart-maintenance").apply { isDaemon = true }
    }
    /** Screen sharing has its own thread: its request may wait on the server for support's taps without holding up the rest. */
    private val screenExec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "smart-maintenance-screen").apply { isDaemon = true }
    }
    private val verifier = SmVerifier()

    lateinit var installationId: String
        private set

    private var token: String? = null
    private var tokenExpires: Instant? = null

    @Volatile
    var sendingEnabled = true
        private set
    private var heartbeatSeconds = 300L
    private var maxEvents = 100
    private var maxBytes = 256 * 1024

    private var heartbeatTimer: ScheduledFuture<*>? = null
    private var flushTimer: ScheduledFuture<*>? = null
    private var fastTimer: ScheduledFuture<*>? = null
    private var screenTimer: ScheduledFuture<*>? = null

    /** Set by the platform (the Android module does it in `SmartMaintenanceAndroid.start`) to offer screen sharing. */
    @Volatile
    var screenHost: SmScreenHost? = null

    @Volatile
    private var closed = false
    private var failures = 0
    private var notBefore = 0L
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    var session: SmSession? = null
        private set

    // The last 50 steps, oldest first (memory only: they travel with the next error or crash)
    private val steps = ArrayDeque<Map<String, Any?>>()

    fun addStep(type: String, message: String, data: Map<String, Any?>? = null) {
        if (closed || message.isBlank()) return
        val s = buildMap {
            put("at", Instant.now().toString())
            put("type", if (type in STEP_TYPES) type else "custom")
            put("message", (if (message.length > 200) message.substring(0, 200) else message).replace(secretValue, "[redacted]"))
            data?.let { put("data", cleanForSending(it, 2)) }
        }
        synchronized(steps) {
            steps.addLast(s)
            while (steps.size > 50) steps.removeFirst()
        }
    }

    /** The steps so far (what an error event carries). */
    fun steps(): List<Map<String, Any?>> = synchronized(steps) { steps.toList() }
    private val listeners = CopyOnWriteArrayList<SmSessionListener>()

    internal var deviceFacts: Map<String, String> = emptyMap()
    @Volatile private var user: Map<String, Any?>? = null
    @Volatile private var userSaid = false // the app called setUser or clearUser: send it (null = signed out)

    private fun userChanged(u: Map<String, Any?>?) {
        user = u
        userSaid = true
        exec.execute { quietly { store.set("user", if (u == null) "" else Json.stringify(u)) } }
        if (token != null) heartbeat() // Care shows the new user at once
    }

    /** The device (the app's name and serial win) and, once the app has said it, the user. */
    private fun MutableMap<String, Any?>.putWho() {
        val d = LinkedHashMap<String, String>(deviceFacts)
        config.deviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { d["name"] = it }
        config.serial?.trim()?.takeIf { it.isNotEmpty() }?.let { d["serial"] = it }
        val device = LinkedHashMap<String, Any?>(d.mapValues { (_, v) -> v.take(80) })
        config.deviceDetails?.takeIf { it.isNotEmpty() }?.let { device["details"] = LinkedHashMap(it) }
        put("device", device)
        if (userSaid) put("user", user)
    }

    private fun begin() {
        store.get("user")?.let { saved ->
            userSaid = true
            user = if (saved.isEmpty()) null else Json.parseObject(saved)
        }
        installationId = secrets.read("installationId") ?: ""
        if (installationId.isEmpty()) {
            installationId = newUuid() // random, once; never tied to the hardware
            secrets.write("installationId", installationId)
        }
        token = secrets.read("token")
        tokenExpires = secrets.read("tokenExpires")?.let { runCatching { Instant.parse(it) }.getOrNull() }
        if (config.captureUncaught) hookUncaught()
        exec.execute { quietly { store.prune() } }
        exec.schedule({ heartbeatNow() }, 2, TimeUnit.SECONDS) // the first contact happens in the background
        heartbeatTimer = exec.scheduleWithFixedDelay({ heartbeatNow() }, heartbeatSeconds, heartbeatSeconds, TimeUnit.SECONDS)
    }

    /** Stops timers and closes the database (tests, or when the user signs out of the app). */
    fun close() {
        if (closed) return
        closed = true
        if (Thread.getDefaultUncaughtExceptionHandler() === uncaught) Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        exec.submit { quietly { store.close() } }
        screenExec.shutdownNow()
        exec.shutdown()
        try { exec.awaitTermination(5, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
        if (current === this) current = null
    }

    /** When the user signs out: forget the token (the installation id stays). */
    fun signOut(): Future<*> = exec.submit { forgetToken() }

    @Synchronized
    private fun forgetToken() {
        token = null
        tokenExpires = null
        secrets.delete("token")
        secrets.delete("tokenExpires")
    }

    // ---------------------------------------------------------------- capturing

    private val uncaught = Thread.UncaughtExceptionHandler { t, e ->
        try {
            // Written at once on the crashing thread: the process may end right after this
            // (with any errors still waiting to be saved)
            store.enqueueAll(takeWaiting() + event("crash", e.toString(), e.stackTraceToString(), null, "uncaught", null, "none", "fatal", mapOf("thread" to t.name), null))
        } catch (_: Throwable) {}
        previousHandler?.uncaughtException(t, e)
    }

    private fun hookUncaught() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(uncaught)
    }

    private fun event(
        type: String, message: String?, stack: String?, module: String?, operation: String?, errorCode: String?,
        businessImpact: String, severity: String?, context: Map<String, Any?>?, traceId: String?,
    ): Map<String, Any?> = buildMap {
        put("eventId", newUuid())
        put("type", type)
        severity?.let { put("severity", it) }
        put("occurredAt", Instant.now().toString())
        module?.let { put("module", it) }
        operation?.let { put("operation", it) }
        errorCode?.let { put("errorCode", it) }
        message?.let { put("message", cleanForSending(if (it.length > 2000) it.substring(0, 2000) else it)) }
        stack?.let { put("stack", cleanForSending(if (it.length > 8000) it.substring(0, 8000) else it)) }
        if (traceId != null && Regex("^[0-9a-f]{32}$").matches(traceId)) put("traceId", traceId)
        put("businessImpact", businessImpact)
        context?.let { put("context", cleanForSending(it)) }
        if (type in WITH_STEPS) steps().takeIf { it.isNotEmpty() }?.let { put("breadcrumbs", it) }
        user?.let { put("user", it) }
    }

    @JvmOverloads
    fun track(
        type: String,
        message: String? = null,
        stack: String? = null,
        module: String? = null,
        operation: String? = null,
        errorCode: String? = null,
        businessImpact: String = "none",
        severity: String? = null,
        context: Map<String, Any?>? = null,
        traceId: String? = null,
    ) {
        if (closed) return
        val e = event(type, message, stack, module, operation, errorCode, businessImpact, severity, context, traceId)
        waiting.add(e)
        // One save for everything that arrives before the background thread gets to it
        if (saving.compareAndSet(false, true)) {
            try {
                exec.execute { saving.set(false); quietly { store.enqueueAll(takeWaiting()); soon() } }
            } catch (_: Exception) { saving.set(false) }
        }
    }

    private val waiting = ConcurrentLinkedQueue<Map<String, Any?>>()
    private val saving = AtomicBoolean(false)

    private fun takeWaiting(): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        while (true) out.add(waiting.poll() ?: break)
        return out
    }

    private fun soon() {
        if (flushTimer?.isDone == false) return
        val wait = maxOf(500L, notBefore - System.currentTimeMillis()) // a short wait gathers what happens together
        flushTimer = exec.schedule({ flushNow() }, wait, TimeUnit.MILLISECONDS)
    }

    // ---------------------------------------------------------------- token

    @Synchronized
    private fun ensureToken(): String? {
        val exp = tokenExpires
        if (token != null && exp != null && exp.isBefore(Instant.now().plusSeconds(3 * 86_400))) {
            try {
                val r = api.post("token", emptyMap(), token)
                saveToken(r["token"] as String, r["expiresAt"].asStr())
            } catch (e: SmApiException) {
                if (e.unauthorized) forgetToken()
            }
        }
        token?.let { return it }
        val boot = config.enrol.token() // the app's backend, after the user signed in
        if (boot.isNullOrEmpty()) return null
        val r = api.post(
            "register",
            buildMap {
                put("installationId", installationId)
                put("platform", config.platform)
                put("mode", config.mode)
                config.version?.let { put("version", it) }
                config.build?.let { put("build", it) }
                put("sdkVersion", "android-$SDK_VERSION")
                putWho()
            },
            boot,
        )
        saveToken(r["token"] as String, r["expiresAt"].asStr())
        applyConfig(r["config"])
        return token
    }

    private fun saveToken(t: String, expiresAt: String?) {
        token = t
        tokenExpires = expiresAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        secrets.write("token", t)
        if (expiresAt != null) secrets.write("tokenExpires", expiresAt)
    }

    private fun applyConfig(c: Any?) {
        val m = c.asMap() ?: return
        sendingEnabled = m["enabled"] != false
        val hb = m["heartbeatSeconds"].asInt()
        if (hb != null && hb >= 30 && hb.toLong() != heartbeatSeconds && !closed) {
            heartbeatSeconds = hb.toLong()
            heartbeatTimer?.cancel(false)
            heartbeatTimer = exec.scheduleWithFixedDelay({ heartbeatNow() }, heartbeatSeconds, heartbeatSeconds, TimeUnit.SECONDS)
        }
        m["batch"].asMap()?.let { b ->
            b["maxEvents"].asInt()?.let { maxEvents = it }
            b["maxBytes"].asInt()?.let { maxBytes = it }
        }
    }

    /** A device call with the token; on 401 the token is renewed through enrolment once. */
    private fun call(action: String, body: Map<String, Any?>): Map<String, Any?> {
        val t = ensureToken() ?: throw SmApiException(401, "NOT_ENROLLED", "Not enrolled yet (the app has no enrolment token).")
        return try {
            api.post(action, body, t).also { r -> r["config"]?.let(::applyConfig) }
        } catch (e: SmApiException) {
            if (!e.unauthorized) throw e
            forgetToken()
            val again = ensureToken() ?: throw e
            api.post(action, body, again)
        }
    }

    private fun failed(e: SmApiException?) {
        failures++
        // 1 s, 2 s, 4 s … up to 5 minutes, with jitter; Retry-After wins when the server sends it
        val base = minOf(300L, 1L shl minOf(failures - 1, 9))
        val wait = e?.retryAfterSeconds?.times(1000) ?: (base * 1000 * (0.5 + rnd.nextDouble())).toLong()
        notBefore = System.currentTimeMillis() + wait
    }

    // ---------------------------------------------------------------- sending

    /** Sends what's queued, in batches, in the background. The Future completes when this run is over. */
    fun flush(): Future<*> = exec.submit { flushNow() }

    private fun flushNow() {
        if (closed || !sendingEnabled || System.currentTimeMillis() < notBefore) return
        try {
            while (!closed && sendingEnabled) {
                val batch = store.batch(maxEvents, maxBytes)
                if (batch.isEmpty()) break
                val r = try {
                    call("events", mapOf("events" to batch.map { Json.parse(it.json) }))
                } catch (e: SmApiException) {
                    if (e.status == 413) {
                        maxEvents = maxOf(1, maxEvents / 2)
                        continue
                    }
                    if (e.code == "NOT_ENROLLED" || e.forbidden) break // keep them; try again later
                    failed(e)
                    soon()
                    break
                }
                failures = 0
                val done = HashSet<String>()
                r["accepted"].asList()?.forEach { done.add(it.toString()) }
                r["duplicates"].asList()?.forEach { done.add(it.toString()) }
                // A rejection for the id, schema or a conflict will never be accepted: drop it
                r["rejected"].asList()?.mapNotNull { it.asMap() }?.forEach {
                    if (it["code"] in listOf("INVALID_ID", "INVALID_SCHEMA", "CONFLICT")) done.add(it["eventId"].toString())
                }
                store.remove(done)
                if (done.isEmpty()) break // nothing moved: don't spin
            }
        } catch (e: Exception) {
            System.err.println("Smart Maintenance: sending failed: $e")
        }
    }

    // ---------------------------------------------------------------- heartbeat and health

    fun health(): Map<String, Any?> {
        val (count, bytes) = store.queueSize()
        val extra = try { config.health?.facts() ?: emptyMap() } catch (_: Exception) { emptyMap() }
        return buildMap {
            put("sdk", "android-$SDK_VERSION")
            put("platform", config.platform)
            put("mode", config.mode)
            config.version?.let { put("version", it) }
            put("queuedEvents", count)
            put("queuedBytes", bytes)
            put("droppedEvents", store.droppedCount())
            put("sendingEnabled", sendingEnabled)
            put("language", SmTexts.current.language) // the language the SDK shows the user (Care shows it in the session)
            (cleanForSending(extra) as? Map<*, *>)?.forEach { (k, v) -> put(k.toString(), v) }
        }
    }

    /** Tells the server this installation is alive; learns the config (kill switch) and whether a session is open. */
    fun heartbeat(): Future<*> = exec.submit { heartbeatNow() }

    private fun heartbeatNow() {
        if (closed) return
        try {
            val r = call(
                "heartbeat",
                buildMap {
                    put("capabilities", capabilities)
                    put("health", health())
                    config.version?.let { put("version", it) }
                    config.build?.let { put("build", it) }
                    putWho()
                },
            )
            failures = 0
            if (config.sync != null) reportSyncNow()
            val open = r["session"].asStr()
            if (open != null && session == null) session = SmSession(open, "requested", emptyList(), 0)
            if (open != null) startFast()
            flushNow()
        } catch (e: SmApiException) {
            if (e.code != "NOT_ENROLLED") failed(e)
        } catch (_: Exception) {}
    }

    val capabilities: List<String>
        // DB_TABLES (the light table list) comes with DB_SCHEMA, so apps don't have to add it
        get() = (config.capabilities + (if ("DB_SCHEMA" in config.capabilities && "DB_TABLES" !in config.capabilities) listOf("DB_TABLES") else emptyList())).filter {
            when (it) {
                "RETRY_DOCUMENT" -> config.sync != null
                "QUERY_LOCAL_DATA", "CREATE_BACKUP", "EXECUTE_REPAIR" -> config.localData != null
                "DB_TABLES", "DB_SCHEMA", "DB_ROWS", "DB_SELECT", "DB_WRITE" -> config.localData?.database() != null
                "DB_EXEC" -> config.localData?.database()?.canAdmin == true
                "SCREEN_VIEW", "SCREEN_CONTROL" -> screenHost != null
                else -> SM_COMMAND_SCOPES.containsKey(it)
            }
        }

    /** The app's sync state for the Sync Center. Call it after each sync attempt too. */
    fun reportSync(): Future<*> = exec.submit { reportSyncNow() }

    private fun reportSyncNow() {
        val s = config.sync ?: return
        if (!sendingEnabled) return
        try { call("sync_report", s.report().toJson()) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- help sessions

    /** Called (on the SDK thread) whenever the session changes; null when there is none. */
    fun addSessionListener(l: SmSessionListener) { listeners.add(l) }
    fun removeSessionListener(l: SmSessionListener) { listeners.remove(l) }

    private val screenListeners = java.util.concurrent.CopyOnWriteArrayList<SmScreenListener>()
    @Volatile private var screenShown = false
    @Volatile private var screenControl = false

    /** Called (on the SDK thread) when support starts or stops watching the screen, or gets or loses control. */
    fun addScreenListener(l: SmScreenListener) { screenListeners.add(l) }
    fun removeScreenListener(l: SmScreenListener) { screenListeners.remove(l) }

    /** Whether support is watching the screen now, and whether they may tap and type. */
    val screenWatched: Boolean get() = screenShown
    val screenControlled: Boolean get() = screenControl

    // The bar over the app: a session runs (End session), and while the screen is shared also Stop sharing
    private fun bar() {
        val s = session
        val active = s != null && s.state == "active"
        val sharing = active && "screen.view" in s!!.scopes && "SCREEN_VIEW" in capabilities
        try {
            screenHost?.session(active, sharing, sharing && screenControl, Runnable { stopSharing() }, Runnable { stop() })
        } catch (_: Exception) {}
    }

    private fun screenStatus(watching: Boolean, control: Boolean) {
        val changed = watching != screenShown || control != screenControl
        screenShown = watching
        screenControl = control
        bar()
        if (!changed) return
        for (l in screenListeners) try { l.changed(watching, control) } catch (_: Exception) {}
    }

    /**
     * For your own "Get help" screen: the permissions this build can offer (from `capabilities`), in a sensible order.
     * Show each with `SmTexts.current.scope(it)`; health.read and logs.read are the usual defaults.
     */
    fun offeredScopes(): List<String> = capabilities.mapNotNull { SM_COMMAND_SCOPES[it] ?: SM_SCREEN_SCOPES[it] }.distinct()

    private fun emit(s: SmSession?) {
        session = s
        bar()
        for (l in listeners) try { l.changed(s) } catch (_: Exception) {}
    }

    private fun <T> run(callback: SmCallback<T>?, body: () -> T): Future<T> = exec.submit<T> {
        try {
            body().also { callback?.done(it, null) }
        } catch (e: Exception) {
            callback?.done(null, e)
            throw e
        }
    }

    /** The user asks for help: the session carries the code they read to support. */
    @JvmOverloads
    fun requestHelp(scopes: List<String>, minutes: Int = 30, callback: SmCallback<SmSession>? = null): Future<SmSession> = run(callback) {
        val r = call("session_request", mapOf("scopes" to scopes, "minutes" to minutes))
        val s = SmSession(
            id = r["sessionId"] as String,
            state = "requested",
            scopes = r["scopes"].asList()?.map { it.toString() } ?: scopes,
            minutes = r["minutes"].asInt() ?: minutes,
            code = r["code"].asStr(),
            codeExpiresAt = r["codeExpiresAt"].asStr()?.let { runCatching { Instant.parse(it) }.getOrNull() },
        )
        emit(s)
        startFast()
        s
    }

    /** The user taps Allow (they may untick scopes first). */
    @JvmOverloads
    fun allow(scopes: List<String>? = null, callback: SmCallback<SmSession>? = null): Future<SmSession> = run(callback) {
        val s = session ?: throw IllegalStateException("No session.")
        val r = call("session_consent", buildMap { put("sessionId", s.id); scopes?.let { put("scopes", it) } })
        setSession(r["session"])
        session!!
    }

    /**
     * Asks the user before support changes the app's data (each DB_WRITE, and each DB_EXEC that isn't a read). Called on the
     * SDK's background thread; return true to allow. By default SmScreenAndroid asks over the app. Without either, changes
     * are refused: the user must always be asked.
     */
    @Volatile var approveChange: ((SmChange) -> Boolean)? = null

    /** The user turns permissions on or off while the session runs (the built-in Get help screen does it with switches).
     *  Turning off screen.view stops screen sharing at once. */
    @JvmOverloads
    fun updateScopes(scopes: List<String>, callback: SmCallback<SmSession>? = null): Future<SmSession> = run(callback) {
        val s = session ?: throw IllegalStateException("No session.")
        val r = call("session_scopes", mapOf("sessionId" to s.id, "scopes" to scopes))
        setSession(r["session"])
        session!!
    }

    /** null = allowed (or nothing to ask); otherwise the refusal to send back. */
    private fun askFirst(type: String, params: Map<String, Any?>): SmOutcome? {
        val sql = params["sql"]?.toString()?.trim() ?: ""
        if (type == "DB_EXEC" && Regex("^(select|with|pragma|explain)\\b", RegexOption.IGNORE_CASE).containsMatchIn(sql)) return null
        if (type != "DB_WRITE" && type != "DB_EXEC") return null
        val change = SmChange(type, params["op"]?.toString(), params["table"]?.toString(), (params["rowids"] as? List<*>)?.size,
            if (type == "DB_EXEC") sql else null)
        val own = approveChange
        val answer: Boolean? = try {
            if (own != null) own(change) else screenHost?.ask(change, 120_000L)
        } catch (_: Exception) { null }
        return when {
            answer == true -> null
            answer == false -> SmOutcome.failed("USER_REFUSED", mapOf("message" to "The user didn’t allow this change."))
            own == null && screenHost == null -> SmOutcome.failed("NEEDS_APPROVAL", mapOf("message" to "The app can’t ask the user (no screen host and no approveChange)."))
            else -> SmOutcome.failed("NO_ANSWER", mapOf("message" to "The user didn’t answer within 2 minutes."))
        }
    }

    /** The user stops sharing the screen only: support no longer sees or controls the app, and the session keeps
     *  running (support can still read what the user allowed). End the session itself with [stop]. */
    @JvmOverloads
    fun stopSharing(callback: SmCallback<Unit>? = null): Future<Unit> = run(callback) {
        val s = session ?: return@run
        if (s.state != "active") return@run
        screenOff()
        try {
            setSession(call("screen_stop", mapOf("sessionId" to s.id))["session"])
        } catch (_: Exception) {
            // An older server: take screen sharing off the session's permissions instead (when something else stays)
            val rest = s.scopes.filter { it != "screen.view" && it != "screen.control" }
            if (rest.isNotEmpty()) try { setSession(call("session_scopes", mapOf("sessionId" to s.id, "scopes" to rest))["session"]) } catch (_: Exception) {}
        }
        bar()
    }

    /** The user ends the session (End session, or Stop in your own screen). Works in every state. */
    @JvmOverloads
    fun stop(callback: SmCallback<Unit>? = null): Future<Unit> = run(callback) {
        val s = session ?: return@run
        try { call("session_revoke", mapOf("sessionId" to s.id)) } catch (_: Exception) {}
        emit(s.copy(state = "revoked"))
        endFast()
    }

    private fun setSession(j: Any?) {
        val m = j.asMap() ?: return
        val prev = session
        val id = m["id"] as String
        val next = SmSession(
            id = id,
            state = m["state"] as String,
            scopes = m["scopes"].asList()?.map { it.toString() } ?: emptyList(),
            minutes = m["minutes"].asInt() ?: prev?.minutes ?: 0,
            code = if (prev?.id == id) prev.code else null,
            codeExpiresAt = if (prev?.id == id) prev.codeExpiresAt else null,
            expiresAt = m["expiresAt"].asStr()?.let { runCatching { Instant.parse(it) }.getOrNull() },
            operatorName = m["operator"].asMap()?.get("name").asStr(),
        )
        if (prev == null || prev.state != next.state || prev.operatorName != next.operatorName || prev.scopes != next.scopes) emit(next)
        else session = next
    }

    // While a session is open: every second, the session state and (when active) commands
    private fun startFast() {
        if (fastTimer?.isDone == false || closed) return
        fastTimer = exec.scheduleWithFixedDelay({ tick() }, 0, 1, TimeUnit.SECONDS)
    }

    private fun endFast() {
        fastTimer?.cancel(false)
        fastTimer = null
        screenOff()
    }

    private fun tick() {
        val s = session
        if (s == null || closed) return endFast()
        try {
            setSession(call("session_get", mapOf("sessionId" to s.id))["session"])
        } catch (e: SmApiException) {
            if (e.status == 404) {
                emit(null)
                return endFast()
            }
        } catch (_: Exception) {}
        val now = session
        if (now == null || !now.open) return endFast()
        if (now.state == "active") {
            if ("screen.view" in now.scopes && "SCREEN_VIEW" in capabilities) screenOn() else screenOff()
            pollNow()
        } else screenOff()
    }

    // ---------------------------------------------------------------- screen sharing

    private var watching = false
    private var lastFrame: String? = null
    private var lastScreenCall = 0L
    private var screenWidth = 320

    // While support watches: a picture when the screen changed, then (while nothing changes) the request waits on the
    // server for support's taps, so they arrive at once. Every 2 s otherwise, just to ask.
    private fun screenOn() {
        if (screenTimer?.isDone == false || closed) return
        screenTimer = screenExec.scheduleWithFixedDelay({ screenTick() }, 0, 150, TimeUnit.MILLISECONDS)
    }

    private fun screenOff() {
        screenTimer?.cancel(false)
        screenTimer = null
        watching = false
        lastFrame = null
        screenStatus(false, false)
    }

    private fun screenTick() {
        val s = session ?: return
        val host = screenHost ?: return
        if (closed || s.state != "active" || "screen.view" !in s.scopes) return
        if (!watching && System.currentTimeMillis() - lastScreenCall < 2000) return
        try {
            val body = linkedMapOf<String, Any?>("sessionId" to s.id)
            if (host.liveTouch) body["touch"] = true // support's mouse is followed live (finger down, moves, up)
            var hash: String? = null
            if (watching) {
                val f = try { host.capture(screenWidth) } catch (_: Exception) { null }
                if (f != null) {
                    hash = sha256(f.base64)
                    if (hash != lastFrame) body += mapOf("frame" to f.base64, "mime" to f.mime, "w" to f.width, "h" to f.height)
                }
            }
            lastScreenCall = System.currentTimeMillis()
            // Nothing new to show: wait on the server for support's taps (it answers the moment one comes)
            if (watching && !body.containsKey("frame") && "screen.control" in s.scopes && "SCREEN_CONTROL" in capabilities) body["wait"] = true
            val r = call("screen", body)
            // The user tapped Stop (or the session ended) while this request waited on the server: keep the banner off
            val cur = session
            if (cur == null || cur.id != s.id || cur.state != "active") { screenOff(); return }
            if (body.containsKey("frame")) lastFrame = hash
            val now = r["watching"] == true
            val width = r["width"].asInt() ?: 320
            if (width != screenWidth) lastFrame = null // support switched Fast / Sharp
            screenWidth = width
            if (now && !watching) lastFrame = null // someone opened the viewer: send the screen as it is now
            watching = now
            // Control needs both: the server says so and the user allowed it on this device
            val control = r["control"] == true && "screen.control" in s.scopes && "SCREEN_CONTROL" in capabilities
            screenStatus(now, control)
            val inputs = r["inputs"].asList()?.mapNotNull { it.asMap() }.orEmpty()
            if (control && inputs.isNotEmpty()) {
                inputs.forEach { e -> try { host.play(e) } catch (_: Exception) {} }
                screenExec.schedule({ screenTick() }, 60, TimeUnit.MILLISECONDS) // show support the result at once
            }
            if (r["state"] != null && r["state"] != "active") exec.execute { tick() }
        } catch (e: Exception) {
            System.err.println("Smart Maintenance: screen: $e")
        }
    }

    private fun sha256(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    // ---------------------------------------------------------------- commands

    /** Results that never reached the server go first (sent again, never run again), then new commands. */
    fun pollCommands(): Future<*> = exec.submit { pollNow() }

    private fun pollNow() {
        if (closed) return
        try {
            resendUnsent()
            val r = call("commands", emptyMap())
            r["commands"].asList()?.mapNotNull { it.asMap() }?.forEach { process(it) }
        } catch (e: Exception) {
            System.err.println("Smart Maintenance: commands: $e")
        }
    }

    private fun resendUnsent() {
        for (j in store.unsent()) {
            if (j.state == "running") {
                // The app stopped while it ran: we can't tell whether it was applied
                store.journalDone(j.id, "unknown", "INTERRUPTED", null)
                sendResult(j.id, "unknown", "INTERRUPTED", null)
            } else {
                sendResult(j.id, j.status ?: "unknown", j.code, j.result)
            }
        }
    }

    private fun sendResult(id: String, status: String, code: String?, resultJson: String?) {
        try {
            call(
                "command_result",
                buildMap {
                    put("commandId", id)
                    put("status", status)
                    code?.let { put("resultCode", it) }
                    resultJson?.let { put("result", Json.parse(it)) }
                },
            )
            store.journalSent(id)
        } catch (e: SmApiException) {
            // 404 / 409: the server already has a result or the command is gone; nothing more to send
            if (e.status == 404 || e.status == 409) store.journalSent(id)
        }
    }

    private fun process(c: Map<String, Any?>) {
        val id = c["commandId"].toString()
        val type = c["type"].toString()
        if (store.journal(id) != null) return // already handled (its result is resent above)
        var check = verifier.check(c, installationId)
        if (check.reason == "UNKNOWN_KEY" || verifier.isEmpty) {
            try {
                verifier.load(api.get("keys")["keys"].asList() ?: emptyList()) // a new key after a rotation
                check = verifier.check(c, installationId)
            } catch (_: Exception) {}
        }
        val s = session
        var refuse: String? = if (check.ok) null else check.reason
        if (refuse == null && (s == null || s.state != "active" || s.id != c["sessionId"])) refuse = "NO_ACTIVE_SESSION"
        if (refuse == null && !s!!.scopes.contains(SM_COMMAND_SCOPES[type])) refuse = "NOT_ALLOWED_BY_USER"
        if (refuse == null && !capabilities.contains(type)) refuse = "NOT_SUPPORTED"
        if (!store.journalStart(id, type)) return
        if (refuse != null) {
            store.journalDone(id, "failed", refuse, null)
            return sendResult(id, "failed", refuse, null)
        }
        try {
            call("command_ack", mapOf("commandId" to id))
        } catch (e: SmApiException) {
            if (e.status == 409 || e.status == 404) {
                store.journalDone(id, "failed", "NOT_RUNNABLE", null)
                store.journalSent(id)
                return
            }
        }
        val out = runWithTimeout(id, type, check.params)
        // Database answers are already sized by the adapter (under 60 KB): sent whole, not cut to 20 items like other results
        var resultJson = out.result?.let { Json.stringify(if (type.startsWith("DB_")) it else cleanForSending(it)) }
        if (resultJson != null && resultJson.toByteArray(Charsets.UTF_8).size > 60 * 1024) {
            // Too big to send inline: it goes up as an artifact
            resultJson = try {
                val art = upload(id, resultJson.toByteArray(Charsets.UTF_8), "$type.json")
                Json.stringify(mapOf("artifactId" to art, "note" to "The full result is attached."))
            } catch (_: Exception) {
                Json.stringify(mapOf("note" to "The result was too large to send."))
            }
        }
        store.journalDone(id, out.status.wire, out.code, resultJson)
        sendResult(id, out.status.wire, out.code, resultJson)
    }

    /** The app's own code runs on a helper thread with a 3-minute limit, so a stuck adapter can't block the SDK. */
    private fun runWithTimeout(id: String, type: String, params: Map<String, Any?>): SmOutcome {
        val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "smart-maintenance-command").apply { isDaemon = true } }
        return try {
            worker.submit<SmOutcome> { runCommand(id, type, params) }.get(3, TimeUnit.MINUTES)
        } catch (_: TimeoutException) {
            SmOutcome.unknown("TIMEOUT")
        } catch (e: Exception) {
            SmOutcome.failed("ERROR", mapOf("message" to cleanForSending((e.cause ?: e).toString())))
        } finally {
            worker.shutdownNow()
        }
    }

    private fun runCommand(id: String, type: String, params: Map<String, Any?>): SmOutcome = when (type) {
        "GET_APP_HEALTH" -> SmOutcome.ok(health())
        "GET_LOGS" -> {
            val limit = params["limit"].asInt()?.coerceIn(1, 500) ?: 200
            SmOutcome.ok(mapOf("logs" to store.logs(limit, params["level"].asStr())))
        }
        "QUERY_LOCAL_DATA" -> config.localData!!.query(params["queryId"]?.toString() ?: "", params)
        "CREATE_BACKUP" -> {
            val bytes = config.localData!!.backup()
            if (bytes == null || bytes.isEmpty()) {
                SmOutcome.failed("NO_BACKUP")
            } else {
                val art = upload(id, bytes, "backup.db")
                SmOutcome.ok(mapOf("artifactId" to art, "bytes" to bytes.size, "sha256" to sha256Hex(bytes)))
            }
        }
        "RETRY_DOCUMENT" -> config.sync!!.retry(params["documentRef"]?.toString() ?: "", params["documentType"].asStr())
            .also { exec.execute { reportSyncNow() } }
        "EXECUTE_REPAIR" -> config.localData!!.repair(params["repairId"]?.toString() ?: "", params)
        "DB_TABLES", "DB_SCHEMA", "DB_ROWS", "DB_SELECT", "DB_WRITE", "DB_EXEC" -> runDatabase(type, params)
        else -> SmOutcome.failed("NOT_SUPPORTED")
    }

    private fun runDatabase(type: String, params: Map<String, Any?>): SmOutcome {
        val db = config.localData?.database() ?: return SmOutcome.failed("NOT_SUPPORTED")
        askFirst(type, params)?.let { return it }
        return try {
            SmOutcome.ok(when (type) {
                "DB_TABLES" -> db.tableList()
                "DB_SCHEMA" -> db.schema()
                "DB_ROWS" -> {
                    val f = (params["filters"] as? Map<*, *>)?.entries?.associate { "${it.key}" to "${it.value}" }
                    if (f != null && db.supportsFilters) {
                        db.rows(params["table"]?.toString() ?: "", params["offset"].asInt() ?: 0, params["limit"].asInt() ?: 50,
                            params["search"].asStr(), params["orderBy"].asStr(), params["desc"] == true, f) + ("filtered" to true)
                    } else db.rows(params["table"]?.toString() ?: "", params["offset"].asInt() ?: 0, params["limit"].asInt() ?: 50,
                        params["search"].asStr(), params["orderBy"].asStr(), params["desc"] == true)
                }
                "DB_SELECT" -> db.select(params["sql"]?.toString() ?: "", params["limit"].asInt() ?: 200)
                "DB_EXEC" -> db.exec(params["sql"]?.toString() ?: "", params["limit"].asInt() ?: 200)
                else -> if (params["op"] in listOf("deleteMany", "updateMany", "truncate")) {
                    @Suppress("UNCHECKED_CAST")
                    db.writeMany(params["op"].toString(), params["table"]?.toString() ?: "", (params["rowids"] as? List<*>)?.mapNotNull { (it as? Number)?.toLong() },
                        params["values"] as? Map<String, Any?>)
                } else {
                    @Suppress("UNCHECKED_CAST")
                    db.write(params["op"]?.toString() ?: "", params["table"]?.toString() ?: "", (params["rowid"] as? Number)?.toLong(), params["values"] as? Map<String, Any?>)
                }
            })
        } catch (e: IllegalArgumentException) {
            SmOutcome.failed(e.message ?: "BAD_REQUEST")
        } catch (e: Exception) {
            SmOutcome.failed("DB_ERROR", mapOf("message" to (e.message ?: e.toString()).take(300)))
        }
    }

    /** Uploads in parts with a checksum; a part that fails is sent again (the server replaces it). */
    private fun upload(commandId: String, bytes: ByteArray, name: String): String {
        val init = call("artifact_init", mapOf("commandId" to commandId, "bytes" to bytes.size, "sha256" to sha256Hex(bytes), "name" to name))
        val artifactId = init["artifactId"] as String
        val part = init["partBytes"].asInt()!!
        val parts = init["parts"].asInt()!!
        for (i in 0 until parts) {
            val chunk = bytes.copyOfRange(i * part, minOf(bytes.size, (i + 1) * part))
            var attempt = 0
            while (true) {
                try {
                    call("artifact_part", mapOf("artifactId" to artifactId, "index" to i, "data" to Base64.getEncoder().encodeToString(chunk)))
                    break
                } catch (e: SmApiException) {
                    if (!e.retryable || attempt >= 3) throw e
                    Thread.sleep(1000L shl attempt)
                    attempt++
                }
            }
        }
        call("artifact_complete", mapOf("artifactId" to artifactId))
        return artifactId
    }
}
