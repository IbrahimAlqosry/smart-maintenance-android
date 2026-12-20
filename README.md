# Smart Maintenance for Android

Error reporting, an offline queue, and consented remote help for **QosriStudio Care** (Smart Maintenance), for native
Android apps (Kotlin or Java). It speaks the same protocol as the Flutter, web and .NET SDKs.

- **Never slows the app**: every call returns at once; sending happens on one background thread with backoff.
- **Works offline**: events wait in a local SQLite queue (20 MB by default, least important dropped first).
- **Private by default**: secret-looking keys and values (tokens, passwords, card numbers…) are removed before sending.
- **Which device and who**: the device (name, maker, model, system, your serial or asset tag) and the signed-in user go with each
  error, so support knows which device and who; optional extra details for both.
- **Safe remote help**: support can only act inside a session the user started and allowed. Every command is signed
  (Ed25519), checked against this installation, its expiry and the scopes the user ticked, and journaled so it never
  runs twice.

Android 8.0 (API 26) or newer. No third-party dependencies.

## Contents

- [Example: a complete test app](EXAMPLE.md)
- [Install](#install)
- [Start it](#start-it)
- [Send the device data and the signed-in user](#send-the-device-data-and-the-signed-in-user)
- [The customer code: from your backend](#the-customer-code-from-your-backend)
- [Report](#report)
- [Remote help: how a session works](#remote-help-how-a-session-works)
- [Get help: the ready-made dialog](#get-help-the-ready-made-dialog)
- [Get help: your own screen](#get-help-your-own-screen)
- [Your app's language](#your-apps-language)
- [Let support open your database (DB Studio)](#let-support-open-your-database-db-studio)
- [Support asks before changing data](#support-asks-before-changing-data)
- [Permissions during the session](#permissions-during-the-session)
- [Filter by column](#filter-by-column)
- [Let support see and use the app's screen](#let-support-see-and-use-the-apps-screen)
- [The screen-sharing banner: position, size, your own](#the-screen-sharing-banner-position-size-your-own)
- [Repairs (approved by a second admin)](#repairs-approved-by-a-second-admin)
- [Stuck documents (offline sync)](#stuck-documents-offline-sync)
- [App health](#app-health)
- [All options](#all-options)
- [Sign-out, kill switch and privacy](#sign-out-kill-switch-and-privacy)
- [Tests](#tests)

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
    implementation("com.github.IbrahimAlqosry.smart-maintenance-android:smart-maintenance:0.4.1")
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

## Send the device data and the signed-in user

Care shows support **which device** and **who** each error came from. Part of it the SDK reads by itself; the rest you
add.

| Field | Where it comes from |
|---|---|
| `name` | Automatic: the device's name from Settings (Android 7.1 and later). Yours wins when you pass `deviceName`. |
| `manufacturer`, `model` | Automatic: `Build.MANUFACTURER` and `Build.MODEL` (Samsung SM-T505). |
| `os`, `osVersion` | Automatic: Android and `Build.VERSION.RELEASE`. |
| `serial` | Yours: Android 10 and later doesn't give apps the hardware serial, so pass your asset tag or the serial from your device management. |
| `details` | Yours, optional: anything else support should see (branch, counter, store…). |
| user `id`, `name`, `details` | Yours: call `setUser` after sign-in, `clearUser` on sign-out. |

A complete example:

```kotlin
SmartMaintenanceAndroid.start(
    this,
    SmConfig(
        baseUrl = "https://qosristudio-site.vercel.app/api/sm",
        platform = "android",
        enrol = SmEnrol { myBackend.smartMaintenanceToken() },
        deviceName = "Front desk tablet",                        // optional
        serial = assetTag(this),                                 // optional, see below
        deviceDetails = mapOf("branch" to "Aden", "counter" to "3"), // optional
    ),
)

// After sign-in (and when someone else signs in on a shared device)
SmartMaintenance.setUser(user.id, user.fullName, mapOf("role" to user.role))

// On sign-out
SmartMaintenance.clearUser()
```

From Java: `SmartMaintenance.setUser(id, name, details)` and `SmartMaintenance.clearUser()`.

**Where to get a serial or asset tag.** Your backend often knows which device this is (the same call that gives the
enrolment token can return it), or the app saves it once in a setup screen. On managed devices, the device management
can send it as app configuration:

```kotlin
fun assetTag(context: Context): String? =
    (context.getSystemService(Context.RESTRICTIONS_SERVICE) as RestrictionsManager)
        .applicationRestrictions.getString("asset_tag") // the key you set in your device management
```

Leave `serial` out if you have none.

**When it's sent.** The device goes with enrolment and every heartbeat (every 5 minutes), so Care always has the
latest. It's read once when the SDK starts: to change the name, serial or details, start the SDK again with the new
config. The user can change any time; `setUser` and `clearUser` send it at once and every error after that carries it.

**What support sees.** On the installation, on each error of an incident (with how many users it hit), in the session
header and in the bug text sent to Work, for example:

```
Mona Adel (42) · role: Cashier
Front desk tablet · Samsung SM-T505 · Android 14 · serial POS-00417 · branch: Aden, counter: 3
```

Each error keeps the user who was signed in when it happened, so a shared device that changes hands stays clear.

**Limits.** Each text is cut at 80 characters (details: keys 40, values 120), at most 12 details each. Never put
secrets in them: keys that look like secrets (`password`, `token`, `apiKey`…) are dropped, and numbers that look like
card numbers are hidden.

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

## Remote help: how a session works

Support can only look at or act on the app inside a **help session the user starts**:

1. **The user** taps your "Get help" button, ticks what support may do, picks how long (15, 30 or 60 minutes by
   default), and gets an **8-digit code** (it works once, for 10 minutes).
2. **Support**, in QosriStudio: **Care → Session → Help a user**, types the code and clicks **Take the session**
   (two-step sign-in is required).
3. **The user** sees who it is ("Mona from support asks to: …") and taps **Allow**. They can untick items first.
4. **Support** runs commands under **Commands**: only what the user allowed and your app supports. Each command is
   signed (Ed25519) and checked on the device (signature, this installation, expiry, what was allowed), and written to
   a local journal before it runs, so it never runs twice. Answers show under the command; backups show with
   **Open in DB Studio** and **Download**.
5. Either side ends it: the user taps **Stop** (always visible), support clicks **End session**, or the time runs out.

| The user allows | Command in QosriStudio | Who can run it | What your app adds |
|---|---|---|---|
| See the app's health (`health.read`) | `GET_APP_HEALTH` | any team member | nothing; add your own facts with `health` |
| Read the app's recent logs (`logs.read`) | `GET_LOGS` | any team member | nothing; lines come from `log(...)` |
| Run approved read-only checks on local data (`db.read`) | `QUERY_LOCAL_DATA` | any team member | `query` in a local data adapter |
| Take a backup of the local data (`backup.create`) | `CREATE_BACKUP` | team admins | `backup` in a local data adapter |
| Send stuck documents again (`sync.retry`) | `RETRY_DOCUMENT` | team admins | a sync adapter |
| Run an approved repair (`repair.execute`) | `EXECUTE_REPAIR` | team admins, **approved by a second admin** | `repair` in a local data adapter |
| See this app's screen (`screen.view`) | `SCREEN_VIEW` (the viewer in the session) | any team member | list it in `capabilities` |
| Tap and type in this app (`screen.control`) | `SCREEN_CONTROL` | team admins | list it in `capabilities` |

List every command your build supports in `capabilities`. The server never sends a command that isn't listed, and the
"Get help" screen only offers what your app supports (health and logs are ticked by default; the user ticks the rest).

**Limits:** a command expires 10 minutes after it's sent; its parameters are up to 4 KB and its answer up to 64 KB; a
backup is up to 20 MB, uploaded in parts with a SHA-256 checksum, encrypted at rest and kept 7 days. Opening or
downloading a backup needs two-step sign-in and is written to the audit log.

## Get help: the ready-made dialog

```kotlin
helpButton.setOnClickListener { SmHelp.show(activity) }          // SmHelp.show(activity, listOf(10, 30)) for other times
```

The dialog lets the user tick what support may do and for how long, shows the code, asks before support starts, and
keeps a **Stop** button visible the whole time.

## Get help: your own screen

Build the whole flow in your own design (your branding, your permission prompts) instead of `SmHelp.show`:

```kotlin
val sm = SmartMaintenance.instance ?: return
val t = SmTexts.current                       // the words in the app's language (see below), or use your own

// 1. What to offer: the permissions this build supports, with the words to show for each
val offered: List<String> = sm.offeredScopes()            // e.g. health.read, logs.read, db.read, screen.view…
offered.forEach { addCheckbox(it, t.scope(it), checked = it == "health.read" || it == "logs.read") }

// 2. Follow the session: called on a background thread whenever it changes
sm.addSessionListener { s ->
    runOnUiThread {
        when (s?.state) {
            null -> showAskScreen()
            "requested" -> showCode(s.code, s.codeExpiresAt)                  // the user reads it to support
            "claimed" -> showAllowPrompt(s.operatorName, s.scopes, s.minutes) // ask before support starts
            "active" -> showHelping(s.operatorName, s.scopes, s.expiresAt)    // keep a Stop button visible
            else -> showEnded(s.state)                                        // revoked, closed or expired
        }
    }
}

// 3. Know when support is watching the screen (and whether they control it)
sm.addScreenListener { watching, control -> runOnUiThread { showScreenNotice(watching, control) } }

// 4. The user's choices
sm.requestHelp(chosenScopes, minutes = 30) { s, error -> /* show s?.code, or the error */ }
sm.allow()                              // the user taps Allow; sm.allow(listOf("health.read")) allows fewer
sm.stop()                               // the user taps Stop: ends the session (or the request) at once
```

`sm.session` is the session now, `sm.screenWatched` and `sm.screenControlled` the screen state. Each call also returns
a `Future`, for Java or blocking code. Remove your listeners with `removeSessionListener` / `removeScreenListener`.

## Your app's language

Every word the SDK shows (the Get help dialog, the screen-sharing banner and the permission names) follows the app's
language. English, Arabic, Spanish and French are built in; Arabic is laid out right to left.

```kotlin
SmTexts.use("ar")                                        // e.g. at start and when the user changes language
SmTexts.use(SmTexts.forLanguage("fr").copy(              // or your own wording for any text
    bannerControl = "Notre support voit et contrôle l’app",
    scopes = SmTexts.forLanguage("fr").scopes + ("screen.view" to "Voir mon écran"),
))
SmTexts.use(SmTexts().copy(language = "de", stop = "Beenden", bannerWatching = "Der Support sieht diese App" /* … */))
```

Without a call the phone's language is used when it's built in, otherwise English. A change shows at once, even on a
banner already on screen. Care shows support the language the app uses, in the session's health.

## Let support open your database (DB Studio)

If the app keeps its data in SQLite, `SmSqliteBackup` gives support a **read-only copy** (SQLite's backup, safe while the
app writes) and runs only the checks you list:

```kotlin
SmConfig(
    // …baseUrl, platform, enrol…
    capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "QUERY_LOCAL_DATA", "CREATE_BACKUP"),
    localData = SmSqliteBackup(
        context, "shop.db",                                       // the name you gave SQLiteOpenHelper / Room
        mapOf(
            // QUERY_LOCAL_DATA: counts and references only, never customer content
            "unsent_invoices" to { db ->
                db.rawQuery("SELECT ref FROM invoices WHERE status <> 'posted'", null).use { c ->
                    val refs = buildList { while (c.moveToNext()) add(c.getString(0)) }
                    mapOf("count" to refs.size, "refs" to refs)
                }
            },
        ),
    ),
)
```

Then in a session: the user ticks **Take a backup of the local data**; an admin runs **Create a backup** and clicks
**Open in DB Studio**: the copy opens read-only on the admin's PC. For **Read local data**, support types the check's id
as parameters, like `{"queryId": "unsent_invoices"}`. Backups are up to 20 MB.

### The App database tab

`SmSqliteBackup` also opens Care's **App database** tab: support sees the tables and rows live, searches and sorts
them, and runs read-only queries. Add the commands to `capabilities`:

```kotlin
capabilities = listOf(/* … */ "CREATE_BACKUP", "DB_SCHEMA", "DB_ROWS", "DB_SELECT", "DB_WRITE", "DB_EXEC"),
```

- Reading (`DB_SCHEMA`, `DB_ROWS`, `DB_SELECT`) needs the user to tick **Look at this app's data on this device**. The
  database is opened read-only for it.
- `DB_WRITE` lets support edit, add or delete one row at a time, only when the user ticks **Change data in this app for
  me**. QosriStudio takes a backup first, each change runs in a transaction against the table's real columns, and the
  audit log keeps the row before and after. Leave `DB_WRITE` out to keep support read-only. Since 0.3.8 it also changes
  or deletes many ticked rows at once (up to 500) and empties a table.
- `DB_EXEC` (0.3.8) lets support run any one SQL statement: UPDATE or DELETE many rows, and change the structure (create,
  rename or drop tables and columns, add indexes). Same rules: the user's **Change data** tick, a backup first, the
  audit log, and a Care permission of its own (**Run any SQL and change tables**). Leave it out if support shouldn't.
- Not SQLite (or another file)? Implement `database()` in your `SmLocalDataAdapter` with your own `SmDatabase`, or
  return null to turn the tab off.

### Your own database layer (Room, SQLCipher, SQLDelight…)

`SmSqliteBackup` opens the SQLite file by name. If your app uses Room, an encrypted SQLCipher database, SQLDelight or
its own connection pool, let the **app** run each statement instead: the SDK never opens the file, so you keep your
connection, threads, encryption key and rules.

```kotlin
class ShopData(private val context: Context) : SmLocalDataAdapter {
    override fun database(): SmDatabase = SmSqlDatabase(
        // Room (and SQLCipher for Room): the app's own open database
        SmSupportSqlExecutor { AppDatabase.get(context).openHelper.writableDatabase },
        allowChanges = true,                       // false: support may only look
        allowAnySql = true,                        // false: no DB_EXEC, no many-row changes
        hiddenTables = setOf("sessions", "tokens"),  // never listed, opened or named in a query
        guard = { r ->                             // your own rule, checked before anything runs
            if (r.command == "DB_EXEC" && r.sql!!.contains("DROP", ignoreCase = true)) "NOT_ALLOWED" else null
        },
    )
}
```

For anything else, implement `SmSqlExecutor` yourself; the SDK builds the whole App database tab on it:

```kotlin
class MyExecutor(private val db: net.zetetic.database.sqlcipher.SQLiteDatabase) : SmSqlExecutor {
    override fun query(sql: String, args: List<Any?>) = db.rawQuery(sql, args.toTypedArray()).use { it.toSmRows() }
    override fun execute(sql: String, args: List<Any?>): Int {
        db.execSQL(sql, args.toTypedArray())
        return db.rawQuery("SELECT changes()", null).use { it.moveToFirst(); it.getInt(0) }
    }
    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
}
```

- `query` returns rows (`SmSqlRows(columns, rows)`; `Cursor.toSmRows()` makes one), `execute` returns the rows changed,
  `transaction` runs a block all or nothing. They are called on the SDK's thread, one at a time.
- Throw `IllegalArgumentException("NOT_ALLOWED")` (or any code) to refuse: support sees the code. Any other exception
  shows as `DB_ERROR` with its message.
- `SmSupportSqlExecutor` needs `androidx.sqlite` in the app; Room brings it, the SDK doesn't add it.
- The other commands stay yours: keep `backup()` and `query()` in the same adapter (a Room app can copy its file after
  `PRAGMA wal_checkpoint(FULL)`; an encrypted copy opens in DB Studio only with its key).
- Not SQL at all (Realm, files)? Implement `SmDatabase` directly.

## Support asks before changing data

Every change support sends to your app's data (a row edited, added or deleted, many rows at once, an emptied table, or
any SQL that changes something) is shown to the user first, over your app, in the app's language ("Support wants to
change data in this app · Delete 3 rows from invoices", **Allow this change** / **Don’t allow**). It runs only if they
allow it; no answer in 2 minutes counts as no. With `SmScreenAndroid` installed this needs no code. To ask in your own way
(called on the SDK's background thread; return true to allow):

```kotlin
SmartMaintenance.instance.approveChange = { change -> myApprovalScreen.askAndWait(change) }
```

Without either, changes are refused (`NEEDS_APPROVAL`): the user is always asked.

## Permissions during the session

While support helps, the Get help screen shows a switch for each permission. From your own screen:
`SmartMaintenance.instance.updateScopes(listOf("db.read", "health.read"))`. Turning off `screen.view` stops sharing at once.

## Filter by column

The App database tab has a filter box under each column name. `SmSqliteDatabase` and `SmSqlDatabase` filter for you; your
own `SmDatabase` can too by overriding `rows(..., filters)` and `supportsFilters`.

## Let support see and use the app's screen

In a help session, support can watch your app's screen in QosriStudio and, if the user allows it, tap, scroll and
type in it. List the two capabilities; `SmartMaintenanceAndroid.start` does the rest:

```kotlin
capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "SCREEN_VIEW", "SCREEN_CONTROL"),
```

Hide anything else support shouldn't see (card numbers, personal data); it shows black in their picture:

```kotlin
SmScreenAndroid.mask(binding.cardNumber)
```

**What the user sees:** "See this app's screen" and "Tap and type in this app for me" in the Get help dialog (not
ticked by default).

**The bar over the app** (in the app's language), the whole time a session runs:
- **A session runs, nothing shared:** "A support session is running" with **End session**.
- **The screen is shared:** "Support can see this app" (or "…and control this app") with **Stop sharing** and
  **End session**. **Stop sharing** ends only the sharing: support no longer sees or controls the app, and the session
  keeps running with the other permissions. **End session** ends the session.
- **After Stop sharing:** back to "A support session is running" with **End session**.

**Dialogs too:** what the app shows over its screen (dialogs, menus, bottom sheets) is in the picture, and support's
taps and typing reach it.

**What support sees:** **Care → Session → The app's screen → Watch the screen**. With control: click = tap,
right-click = long press, the mouse wheel scrolls, plus a text box, Backspace, Enter and Back.

**How it works on Android:** the picture is the current activity's window as a JPEG (`PixelCopy`, so maps, video and Compose
show as they are). Screens with `FLAG_SECURE` are never sent. Taps and scrolls are real touch events on the activity;
typing goes into the focused `EditText` (or, in Compose, as key presses: mask Compose password fields with `mask` on
their view, since Android can't tell they are passwords).

**Privacy and limits:**
- Only your app is captured, never other apps, the keyboard or the system's own screens.
- Password fields and the views you mask are painted black before the picture leaves the device. Support can't type
  into a password field.
- Pictures are sent only while support has the viewer open, and only when the screen changed (up to about four a second, at
  320 px wide, or 540 px when support picks Sharp). The server keeps only the newest one, not recorded, and deletes it when the session ends.
- Control needs the user's `screen.control`, a team admin with two-step sign-in, and is written to the audit log (what
  kind of input, never the text typed).

## The screen-sharing banner: position, size, your own

The banner is on by default at the bottom. Change it any time, even while it shows:

```kotlin
SmScreenAndroid.banner.position = SmBannerOptions.Position.TOP  // off your bottom navigation and buttons
SmScreenAndroid.banner.bottomOffsetDp = 64                       // or stay at the bottom, above a 64 dp bar
SmScreenAndroid.banner.startSmall = true                         // start as a small pill: "● Support  Stop sharing"
SmScreenAndroid.banner.canShrink = true                          // the user taps the words to shrink or grow it
SmScreenAndroid.banner.draggable = true                          // the user drags it (sideways too when small)
SmScreenAndroid.banner.color = Color.parseColor("#1E3A8A")          // while the screen is shared
SmScreenAndroid.banner.sessionColor = Color.parseColor("#37474F")   // while a session runs without sharing
```

Where the user moved it and whether they shrank it is kept until the session ends. Its words follow `SmTexts`.

**Your own notice instead:** turn the SDK's banner off and show yours. While a session runs it must say so and keep
**End session** visible; while the screen is shared it must say support can see (and control) the app and add
**Stop sharing**:

```kotlin
SmScreenAndroid.banner.visible = false
SmartMaintenance.instance?.addScreenListener { watching, control ->
    runOnUiThread {
        myNotice.isVisible = watching
        myNotice.text = if (control) SmTexts.current.bannerControl else SmTexts.current.bannerWatching
    }
}
myStopSharing.setOnClickListener { SmartMaintenance.instance?.stopSharing() } // the session goes on
myEndSession.setOnClickListener { SmartMaintenance.instance?.stop() }         // ends the session
// Whether a session runs: SmartMaintenance.instance?.addSessionListener { s -> s?.state == "active" }
```

## Repairs (approved by a second admin)

A repair can change business data, so a **second admin approves it** in QosriStudio before the device gets it, and the
user must have ticked **Run an approved repair**. Ship each repair with the app and refuse unknown ids:

```kotlin
localData = object : SmSqliteBackup(context, "shop.db") {
    override fun repair(repairId: String, params: Map<String, Any?>): SmOutcome {
        if (repairId != "FIX_NEGATIVE_STOCK") return SmOutcome.failed("UNKNOWN_REPAIR")
        val fixed = shopDb.writableDatabase.update("stock", ContentValues().apply { put("qty", 0) }, "qty < 0", null)
        return SmOutcome.ok(mapOf("fixed" to fixed))
    }
}
```

Add `"EXECUTE_REPAIR"` to `capabilities`. Support sends `{"repairId": "FIX_NEGATIVE_STOCK"}`. If the app can't tell
whether a change was applied (it was interrupted), answer `SmOutcome.unknown("INTERRUPTED")`.

## Stuck documents (offline sync)

If your app saves documents offline and sends them later, Care's **Sync** tab shows the ones that failed, and support
can send one again (**Send stuck documents again**). Your sync engine stays in charge:

```kotlin
sync = object : SmSyncAdapter {
    override fun report(): SmSyncReport {
        val failed = outbox.failed()
        return SmSyncReport(
            pendingCount = outbox.pendingCount(),
            failedCount = failed.size,
            lastSuccessAt = outbox.lastSuccessAt,              // java.time.Instant
            documents = failed.map { SmSyncDocument(it.ref, "invoice", it.errorCode, dependsOn = it.dependsOn) },
        )
    }

    // RETRY_DOCUMENT: send it again with the document's own fixed idempotency key, so it can't be posted twice
    override fun retry(documentRef: String, documentType: String?): SmOutcome = when (outbox.send(documentRef)) {
        SendResult.SENT -> SmOutcome.ok()
        SendResult.REJECTED -> SmOutcome.failed("REJECTED")
        SendResult.NO_ANSWER -> SmOutcome.unknown("NO_ANSWER")  // it may have arrived: check before trying again
    }
},
capabilities = listOf(/* … */ "RETRY_DOCUMENT"),
```

The report goes with every heartbeat; call `SmartMaintenance.instance?.reportSync()` after each sync run so Care is up
to date. A document whose `dependsOn` documents still fail can't be retried before them.

## App health

`GET_APP_HEALTH` sends the app version, queue size and storage. Add your own facts (counts, states, never customer
content):

```kotlin
health = SmHealth { mapOf("pendingInvoices" to outbox.pendingCount(), "lastSync" to outbox.lastSuccessAt?.toString()) },
```

## All options

| `SmConfig` | Default | What it does |
|---|---|---|
| `baseUrl` | (required) | `https://qosristudio-site.vercel.app/api/sm` |
| `platform` | (required) | `android` |
| `enrol` | (required) | `SmEnrol`: returns an enrolment token from your backend, or null until the user signs in (background thread) |
| `mode` | `online` | `online`, `offline` or `hybrid`: how your app works, shown in Care |
| `version`, `build` | none | `SmartMaintenanceAndroid.appVersion(context)` gives both |
| `capabilities` | health, logs | The commands this build supports (see the table above) |
| `localData` | none | `SmLocalDataAdapter` (or `SmSqliteBackup`): approved queries, backup, repairs |
| `sync` | none | `SmSyncAdapter`: stuck documents |
| `health` | none | `SmHealth`: your own facts for `GET_APP_HEALTH` |
| `deviceName`, `serial`, `deviceDetails` | none | The device data Care shows (see above) |
| `queueBytes` | 20 MB | The offline queue's size; the least important events go first when it's full |
| `captureUncaught` | true | Report uncaught exceptions as crashes (your own handler still runs) |

## Sign-out, kill switch and privacy

- **Sign-out:** call `clearUser()`, and `signOut()` on the instance to forget the installation's token (the
  installation id stays). After the next sign-in the SDK asks your `enrol` callback for a new enrolment token.
- **Kill switch:** switching the app off in QosriStudio (**Care → Apps & customers**) stops all sending at once; the
  SDK checks again with each heartbeat. Your app keeps working.
- **Never sent:** keys that look like secrets (`password`, `token`, `apiKey`, `card`, `cvv`, `iban`, `otp`…) and
  values that look like tokens, JWTs or card numbers are removed on the device, and again on the server. Send
  references and error codes, not customer content.
- **Nothing runs without the user:** support has no access outside a session the user started and allowed, and the
  user can stop it at any time.

## Tests

```bash
./gradlew :core:test                      # protocol, queue, signatures (shared vectors), client against a fake server
./gradlew build                           # also the Android layer (needs the Android SDK)

# End-to-end against a Smart Maintenance server (skipped unless both are set):
SM_SERVER=http://localhost:5380/api/sm SM_APP_KEY=smk_... ./gradlew :core:test
```

MIT licence.
