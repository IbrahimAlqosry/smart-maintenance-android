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
    implementation("com.github.IbrahimAlqosry.smart-maintenance-android:smart-maintenance:0.2.0")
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

## The device and the signed-in user

The SDK sends the device's name, maker, model and Android version on its own. Tell it who is signed in:

```kotlin
SmartMaintenance.setUser(user.id, user.fullName) // after sign-in
SmartMaintenance.clearUser()                     // on sign-out
```

Add `deviceName = "Warehouse scanner 3"` or `serial = "ASSET-00417"` to `SmConfig` to set those yourself.

Optional extra details, up to 12 short texts each, show next to the device and the user (never secrets: keys that
look like them are dropped):

```kotlin
SmConfig(..., deviceDetails = mapOf("branch" to "Aden", "counter" to "3"))
SmartMaintenance.setUser(user.id, user.fullName, mapOf("role" to "Cashier"))
```

Care shows the device and the user on the installation, on each error (with how many users an incident hit), in the
session header and in the bug text sent to Work. Each error keeps the user who was signed in when it happened.
Phones don't give apps their serial number, so `serial` is yours to give: an asset tag, or the serial from your device
management. Leave it out if you have none.

## The customer code: from your backend

The app never sends the customer code itself, and the app key (`smk_…`) never goes in the app. Your **backend**, which
knows who signed in, asks for a 15-minute enrolment token for that user's customer and gives it to the app. So a
user can't pose as another customer, and the key can't be read out of the app.

```
App (user signed in) ──► your backend: "a Care token, please"
your backend ──────────► POST {baseUrl}/enroll_token
                         X-SM-App-Key: smk_…
                         {"tenantCode": "ACME", "tenantName": "Acme Trading"}
                ◄──────── {"token": "smb_…", "expiresInSeconds": 900}
App ◄──── "smb_…"        (your enrol callback returns it; the SDK registers once and then
                          renews its own 30-day token, so this happens again only after a sign-out)
```

- **`tenantCode`**: the customer, 2–40 capital letters, digits or `_`, starting with a letter (`ACME`, `CAIRO_BRANCH_2`).
  Take it from your own sign-in (the user's company), never from the request.
- **`tenantName`** (optional): shown in QosriStudio.
- The customer must exist: add it in QosriStudio (**Care → Customers**) with that code, or switch on **"Customers come
  from this app too"** for the app, and the first token for a new code adds it (named `tenantName`). Otherwise
  the answer is 404, so a typo never makes a stray customer.

**Node:**
```js
app.post('/support/sm-enroll', requireLogin, async (req, res) => {
  const r = await fetch('https://qosristudio-site.vercel.app/api/sm/enroll_token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-SM-App-Key': process.env.SM_APP_KEY },
    body: JSON.stringify({ tenantCode: req.user.customerCode, tenantName: req.user.customerName }),
  })
  res.status(r.status).json(await r.json())
})
```

**ASP.NET Core:**
```csharp
app.MapPost("/support/sm-enroll", async (HttpContext ctx, IHttpClientFactory http) => {
    var code = ctx.User.FindFirst("customer_code")!.Value;   // from YOUR sign-in, not from the request
    var req = new HttpRequestMessage(HttpMethod.Post, "https://qosristudio-site.vercel.app/api/sm/enroll_token") {
        Content = JsonContent.Create(new { tenantCode = code, tenantName = ctx.User.FindFirst("customer_name")?.Value })
    };
    req.Headers.Add("X-SM-App-Key", builder.Configuration["SM_APP_KEY"]);
    var res = await http.CreateClient().SendAsync(req);
    return Results.Content(await res.Content.ReadAsStringAsync(), "application/json", statusCode: (int)res.StatusCode);
}).RequireAuthorization();
```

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
