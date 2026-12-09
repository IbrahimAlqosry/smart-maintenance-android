# Smart Maintenance for Android

Error reporting, an offline queue, and consented remote help for **QosriStudio Care** (Smart Maintenance), for native
Android apps (Kotlin or Java). It speaks the same protocol as the Flutter, web and .NET SDKs.

- **Never slows the app**: every call returns at once; sending happens on one background thread with backoff.
- **Works offline**: events wait in a local SQLite queue (20 MB by default, least important dropped first).
- **Private by default**: secret-looking keys and values (tokens, passwords, card numbers…) are removed before sending.
- **Safe remote help**: support can only act inside a session the user started and allowed. Every command is signed
  (Ed25519), checked against this installation, its expiry and the scopes the user ticked, and journaled so it never
  runs twice.

Android 8.0 (API 26) or newer. No third-party dependencies.

## Install

Two modules: `smart-maintenance-core` (plain Kotlin: protocol, queue, verifier, client) and `smart-maintenance` (the
Android layer: SQLite, Keystore, the "Get help" dialog; it brings `core` with it). They are served by
[JitPack](https://jitpack.io/#IbrahimAlqosry/smart-maintenance-android) from this repo's tags:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

// app/build.gradle.kts
dependencies {
    implementation("com.github.IbrahimAlqosry.smart-maintenance-android:smart-maintenance:0.1.0")
}
```

On a server or any JVM without Android, use `smart-maintenance-core` instead.

## Start it

```kotlin
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val (version, build) = SmartMaintenanceAndroid.appVersion(this)
        SmartMaintenanceAndroid.start(
            this,
            SmConfig(
                baseUrl = "https://qosristudio-site.vercel.app/api/sm",
                platform = "android",
                version = version,
                build = build,
                // Runs on the SDK's background thread: a blocking call to YOUR backend is fine here.
                enrol = SmEnrol { myBackend.smartMaintenanceToken() }, // null until the user signs in
            ),
        )
    }
}
```

**The app key (`smk_…`) never goes in the app.** Your backend keeps it and trades it for a 15-minute enrolment token
for the signed-in customer:

```
POST {baseUrl}/enroll_token
X-SM-App-Key: smk_…
{"tenantCode": "ACME", "tenantName": "Acme Trading"}
→ {"token": "smb_…", "expiresInSeconds": 900}
```

The SDK registers once with that token and then uses its own 30-day installation token, renewed by itself.

## Report

```kotlin
try { postInvoice() } catch (e: Exception) {
    SmartMaintenance.capture(e, module = "sales", operation = "post_invoice", businessImpact = "blocking")
}

SmartMaintenance.trackBusinessEvent("post_invoice", errorCode = "TAX_RATE_MISSING", message = "The tax office rejected it")

SmartMaintenance.log("Sync started") // stays on the phone; support reads it only with the user's consent
```

**Steps before an error.** Every screen (Activity) the user opens and every log line is a step; add your own with
`SmartMaintenance.step("Post invoice", type = "tap")`. The last 50 go with each error and crash, and Care shows them as
"Steps before the error". Steps stay in memory and only leave the phone with an error.

Uncaught exceptions are reported as crashes (written before the app closes and sent on the next start); your own
`UncaughtExceptionHandler` still runs.

## Get help

```kotlin
helpButton.setOnClickListener { SmHelp.show(activity) }
```

The dialog lets the user choose what support may do and for how long, shows the 8-digit code to read to support, asks
before support starts, and keeps a **Stop** button visible the whole time. To build your own screen use
`requestHelp`, `allow`, `stop` and `addSessionListener` on `SmartMaintenance.instance`.

## Your database in DB Studio

If the app keeps its data in SQLite, let support look at it (with the user's consent, read-only, a copy):

```kotlin
SmConfig(…, capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "CREATE_BACKUP"), localData = SmSqliteBackup(context, "shop.db"))
```

In a help session where the user allowed "Take a backup of the local data", an admin runs Create a backup and taps
**Open in DB Studio** in QosriStudio: the copy opens read-only on the admin's PC.

## More commands

`GET_APP_HEALTH` and `GET_LOGS` work out of the box. For the others, pass an adapter and list the command in
`capabilities`:

```kotlin
SmConfig(
    …,
    capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "QUERY_LOCAL_DATA", "CREATE_BACKUP", "RETRY_DOCUMENT"),
    localData = object : SmLocalDataAdapter {
        override fun query(queryId: String, params: Map<String, Any?>) = when (queryId) {
            "unsent_invoices" -> SmOutcome.ok(mapOf("count" to db.countUnsent()))
            else -> SmOutcome.failed("UNKNOWN_QUERY")
        }
        override fun backup(): ByteArray? = db.snapshot() // e.g. VACUUM INTO a temp file
    },
    sync = mySyncAdapter, // report() and retry(documentRef, documentType)
)
```

## Tests

```bash
./gradlew :core:test                      # protocol, queue, signatures (shared vectors), client against a fake server
./gradlew build                           # also the Android layer (needs the Android SDK)

# End-to-end against a Smart Maintenance server (skipped unless both are set):
SM_SERVER=http://localhost:5380/api/sm SM_APP_KEY=smk_... ./gradlew :core:test
```

MIT licence.
