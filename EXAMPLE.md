# Example: a native Android test app

A small Kotlin app that tries every Care feature, like the Flutter demo app:
- setup (app key and customer code);
- device data and a test user (with a PIN field support never sees);
- steps, caught errors, business failures and crashes;
- an invoices screen on the app's own SQLite database, which support can query and back up into DB Studio;
- **Get help**, including watching and controlling the screen.

Screen sharing needs SDK **0.3.0**. With 0.2.0 everything else works: remove `SCREEN_VIEW` and `SCREEN_CONTROL` from
`capabilities`.

## Flutter demo → native Android: the same features

| In the Flutter demo app | In a native Android app (Kotlin) |
|---|---|
| `SmartMaintenance.initialize(SmConfig(...))` in `main()` | `SmartMaintenanceAndroid.start(app, SmConfig(...))` in `Application.onCreate()` |
| **Screen sharing:** `MaterialApp(builder: (context, child) => SmScreen(child: child!))` at the top of the app | **Nothing to wrap.** Add `"SCREEN_VIEW", "SCREEN_CONTROL"` to `capabilities`: `start()` links every activity of the app by itself |
| `SmMask(child: ...)` to hide a widget from support | `SmScreenAndroid.mask(view)` |
| Password fields (`obscureText`) hidden from support | Password `EditText`s (`inputType` password) hidden from support, automatically |
| `navigatorObservers: [SmNavigatorObserver()]` (screens are steps) | Automatic: each activity that opens is a step |
| `SmartMaintenance.step('Tapped …', type: 'tap')` | `SmartMaintenance.step("Tapped …", type = "tap")` |
| `SmartMaintenance.setUser('42', name: 'Mona Adel', details: {...})` | `SmartMaintenance.setUser("42", "Mona Adel", mapOf("role" to "Cashier"))` |
| `SmConfig(deviceName: …, serial: …, deviceDetails: {...})` | `SmConfig(deviceName = …, serial = …, deviceDetails = mapOf(...))` |
| `SmartMaintenance.capture(e, …)` / `trackBusinessEvent(…)` | `SmartMaintenance.capture(e, …)` / `SmartMaintenance.trackBusinessEvent(…)` |
| `localData: ShopDataAdapter(shop)` (query + backup) | `localData = SmSqliteBackup(context, "shop.db", queries)` (query + backup, opens in DB Studio) |
| `SmHelpSheet.show(context)` (Get help) | `SmHelp.show(activity)` (Get help) |

### Linking screen sharing, step by step

1. **Start the SDK in `Application.onCreate()`** with the two screen capabilities:
   ```kotlin
   capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "SCREEN_VIEW", "SCREEN_CONTROL"),
   ```
   That's the whole link: the SDK follows whichever activity is on screen.
2. **If you start the SDK later, from an activity already on screen** (like this demo's setup screen does), tell it
   about that activity once, because it only sees activities that open after it started:
   ```kotlin
   (SmartMaintenance.instance?.screenHost as? SmScreenAndroid)?.attach(this)
   ```
3. **Hide private views:** `SmScreenAndroid.mask(binding.cardNumber)`. Password fields are hidden without it.
   Screens with `FLAG_SECURE` are never sent at all.
4. **Give the user a Get help button:** `SmHelp.show(this)`. They tick "See this app's screen" (and "Tap and type in
   this app for me"), read the code to support, and tap **Allow**.
5. **Support** opens **Care → Session**, types the code, **Take the session**, then **Watch the screen**. The app
   shows a red banner with **Stop** while support watches.

## Files

### `settings.gradle.kts`

```kotlin
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories { google(); mavenCentral(); maven("https://jitpack.io") }
}
rootProject.name = "SmDemoAndroid"
include(":app")
```

### `app/build.gradle.kts`

```kotlin
plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.example.smdemo"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.smdemo"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation("com.github.IbrahimAlqosry.smart-maintenance-android:smart-maintenance:0.3.0") // 0.2.0 without screen sharing
}
```

### `app/src/main/AndroidManifest.xml`

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <application android:name=".DemoApp" android:label="SM demo (Android)" android:theme="@android:style/Theme.Material.Light.DarkActionBar">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <activity android:name=".InvoicesActivity" android:label="Invoices" />
    </application>
</manifest>
```

### `DemoApp.kt`: starts Care once for the whole app

```kotlin
package com.example.smdemo

import android.app.Application
import android.content.Context
import io.github.ibrahimalqosry.smartmaintenance.SmConfig
import io.github.ibrahimalqosry.smartmaintenance.SmEnrol
import io.github.ibrahimalqosry.smartmaintenance.SmHealth
import io.github.ibrahimalqosry.smartmaintenance.android.SmartMaintenanceAndroid
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class DemoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        startCare(this)
    }

    companion object {
        const val SERVER = "https://qosristudio-site.vercel.app/api/sm"
        fun prefs(c: Context) = c.getSharedPreferences("demo", Context.MODE_PRIVATE)

        /** Starts the SDK once the demo is set up (app key + customer code). Safe to call again: it returns the running one. */
        fun startCare(app: Application) {
            val p = prefs(app)
            val appKey = p.getString("appKey", null)?.takeIf { it.isNotBlank() } ?: return
            val tenant = p.getString("tenant", "ACME")!!
            val shop = ShopDb.get(app)
            val (version, build) = SmartMaintenanceAndroid.appVersion(app)
            SmartMaintenanceAndroid.start(app, SmConfig(
                baseUrl = SERVER,
                platform = "android",
                // Normally YOUR backend returns this token after the user signs in. The demo asks Care directly with
                // the app key, which a real app must never ship.
                enrol = SmEnrol { enrolToken(appKey, tenant) },
                mode = "offline",
                version = version,
                build = build,
                capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "QUERY_LOCAL_DATA", "CREATE_BACKUP", "SCREEN_VIEW", "SCREEN_CONTROL"),
                localData = ShopData(app),
                health = SmHealth { mapOf("invoices" to shop.count(), "unsent" to shop.unsent().size) },
                deviceName = p.getString("deviceName", null)?.takeIf { it.isNotBlank() },
                serial = p.getString("serial", null)?.takeIf { it.isNotBlank() },
                deviceDetails = p.getString("branch", null)?.takeIf { it.isNotBlank() }?.let { mapOf("branch" to it) },
            ))
        }

        /** Runs on the SDK's background thread, so blocking here is fine. */
        private fun enrolToken(appKey: String, tenant: String): String? = try {
            val c = URL("$SERVER/enroll_token").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("X-SM-App-Key", appKey)
            c.outputStream.use { it.write(JSONObject(mapOf("tenantCode" to tenant)).toString().toByteArray()) }
            if (c.responseCode == 200) JSONObject(c.inputStream.bufferedReader().readText()).optString("token").ifBlank { null } else null
        } catch (_: Exception) { null }
    }
}
```

### `ShopDb.kt`: the app's own SQLite database, and what support may read

```kotlin
package com.example.smdemo

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.ibrahimalqosry.smartmaintenance.SmOutcome
import io.github.ibrahimalqosry.smartmaintenance.android.SmSqliteBackup

class ShopDb private constructor(c: Context) : SQLiteOpenHelper(c, NAME, null, 1) {
    companion object {
        const val NAME = "demo_shop.db"
        @Volatile private var one: ShopDb? = null
        fun get(c: Context) = one ?: synchronized(this) { one ?: ShopDb(c.applicationContext).also { one = it } }
    }

    data class Invoice(val ref: String, val customer: String, val total: Double, val status: String)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE invoices (ref TEXT PRIMARY KEY, customer TEXT, total REAL, status TEXT)")
        db.execSQL("CREATE TABLE post_attempts (id INTEGER PRIMARY KEY AUTOINCREMENT, ref TEXT, at TEXT, error TEXT)")
        listOf(
            Invoice("INV-1001", "Al Noor Market", 1250.0, "posted"),
            Invoice("INV-1002", "Sahara Foods", 830.5, "posted"),
            Invoice("INV-1003", "Blue Sea Trading", 410.0, "draft"),
            Invoice("INV-1004", "Green Valley", 2290.0, "draft"),
            Invoice("INV-1005", "City Pharmacy", 615.75, "failed"),
        ).forEach { i ->
            db.insert("invoices", null, ContentValues().apply {
                put("ref", i.ref); put("customer", i.customer); put("total", i.total); put("status", i.status)
            })
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun all(): List<Invoice> = readableDatabase.rawQuery("SELECT ref, customer, total, status FROM invoices ORDER BY ref", null).use { c ->
        buildList { while (c.moveToNext()) add(Invoice(c.getString(0), c.getString(1), c.getDouble(2), c.getString(3))) }
    }
    fun count(): Int = readableDatabase.rawQuery("SELECT count(*) FROM invoices", null).use { it.moveToFirst(); it.getInt(0) }
    fun unsent(): List<String> = all().filter { it.status != "posted" }.map { it.ref }
    fun postFailed(ref: String, error: String) {
        writableDatabase.execSQL("UPDATE invoices SET status = 'failed' WHERE ref = ?", arrayOf(ref))
        writableDatabase.execSQL("INSERT INTO post_attempts (ref, at, error) VALUES (?, datetime('now'), ?)", arrayOf(ref, error))
    }
}

/** What support may do with the local data, only in a help session the user allowed:
 *  QUERY_LOCAL_DATA {"queryId":"unsent_invoices"} or {"queryId":"invoice_count"}, and CREATE_BACKUP (opens in DB Studio). */
class ShopData(context: Context) : SmSqliteBackup(context, ShopDb.NAME, mapOf(
    "unsent_invoices" to { db ->
        db.rawQuery("SELECT ref FROM invoices WHERE status <> 'posted' ORDER BY ref", null).use { c ->
            val refs = buildList { while (c.moveToNext()) add(c.getString(0)) }
            mapOf("count" to refs.size, "refs" to refs) // references only, never customer content
        }
    },
    "invoice_count" to { db -> db.rawQuery("SELECT count(*) FROM invoices", null).use { it.moveToFirst(); mapOf("count" to it.getInt(0)) } },
)) {
    override fun query(queryId: String, params: Map<String, Any?>): SmOutcome {
        val r = super.query(queryId, params)
        // An unknown id says which ones exist, so support sees what to put in Parameters
        return if (r.code == "UNKNOWN_QUERY") SmOutcome.failed("UNKNOWN_QUERY", mapOf("queries" to listOf("unsent_invoices", "invoice_count"))) else r
    }
}
```

### `MainActivity.kt`: setup, test user, errors, Get help

```kotlin
package com.example.smdemo

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.ibrahimalqosry.smartmaintenance.SmartMaintenance
import io.github.ibrahimalqosry.smartmaintenance.android.SmHelp
import io.github.ibrahimalqosry.smartmaintenance.android.SmScreenAndroid

class MainActivity : Activity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 40) }
        setContentView(ScrollView(this).apply { addView(list) })
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        list.removeAllViews()
        val sm = SmartMaintenance.instance
        if (sm == null) return setup()
        list.addView(TextView(this).apply {
            textSize = 15f
            text = "Care is running\nInstallation: ${sm.installationId.take(8)}…\nOffers: ${sm.capabilities.joinToString()}"
        })
        button("Sign in as a test user") { signIn() }
        button("Open the invoices screen") { startActivity(Intent(this, InvoicesActivity::class.java)) }
        button("Report an error") {
            try {
                throw IllegalStateException("Demo: invoice total doesn't match its lines")
            } catch (e: Exception) {
                SmartMaintenance.capture(e, module = "Sales", operation = "PostInvoice", errorCode = "TOTAL_MISMATCH",
                    businessImpact = "blocking", context = mapOf("ref" to "INV-1003"))
            }
            sm.flush()
            toast("Error sent: look in Care → Incidents")
        }
        button("Report a business failure") {
            SmartMaintenance.trackBusinessEvent("PostInvoice", module = "Sales", errorCode = "PERIOD_CLOSED",
                message = "The posting period is closed")
            sm.flush()
            toast("Business failure sent")
        }
        button("Crash the app (sent when it opens again)") {
            Handler(Looper.getMainLooper()).post { throw RuntimeException("Demo: uncaught crash") }
        }
        button("Get help") { SmHelp.show(this) } // the user picks what support may do (incl. the screen), reads the code
        button("Change the setup") { DemoApp.prefs(this).edit().clear().apply(); toast("Restart the app to set it up again") }
    }

    /** First run: the app key and customer code from Care → Apps & customers, and optional device data. */
    private fun setup() {
        val p = DemoApp.prefs(this)
        list.addView(TextView(this).apply { text = "Set up the demo"; textSize = 20f })
        val key = field("App key (smk_…)", p.getString("appKey", ""))
        val tenant = field("Customer code", p.getString("tenant", "ACME"))
        val name = field("Device name (optional)", p.getString("deviceName", ""))
        val serial = field("Serial or asset tag (optional)", p.getString("serial", ""))
        val branch = field("Branch (optional)", p.getString("branch", ""))
        button("Start") {
            if (!key.text.startsWith("smk_")) return@button toast("Paste the app key from Care → Apps & customers")
            p.edit().putString("appKey", key.text.toString().trim()).putString("tenant", tenant.text.toString().trim())
                .putString("deviceName", name.text.toString()).putString("serial", serial.text.toString())
                .putString("branch", branch.text.toString()).apply()
            DemoApp.startCare(application)
            // Started from this screen: let screen sharing see it (activities opened later are followed by themselves)
            (SmartMaintenance.instance?.screenHost as? SmScreenAndroid)?.attach(this)
            render()
        }
    }

    /** Who is signed in, as support sees them. The PIN field is never sent, and is black in support's picture. */
    private fun signIn() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        val id = EditText(this).apply { hint = "User id"; setText("42") }
        val name = EditText(this).apply { hint = "Name"; setText("Mona Adel") }
        val role = EditText(this).apply { hint = "Role (optional)"; setText("Cashier") }
        val pin = EditText(this).apply { hint = "PIN (hidden from support)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD }
        listOf(id, name, role, pin).forEach { box.addView(it) }
        AlertDialog.Builder(this).setTitle("Sign in as a test user").setView(box)
            .setPositiveButton("Sign in") { _, _ ->
                SmartMaintenance.setUser(id.text.toString(), name.text.toString(),
                    role.text.toString().takeIf { it.isNotBlank() }?.let { mapOf("role" to it) })
                SmartMaintenance.step("Signed in", type = "auth")
                toast("Signed in: Care shows this user on errors and sessions")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun field(hint: String, value: String?) = EditText(this).apply { this.hint = hint; setText(value ?: "") }.also { list.addView(it) }
    private fun button(title: String, onClick: () -> Unit) = list.addView(Button(this).apply {
        text = title
        setOnClickListener { SmartMaintenance.step("Tapped \"$title\"", type = "tap"); onClick() } // each tap is a step
    })
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
```

### `InvoicesActivity.kt`: a second screen (a step) with a failing post

```kotlin
package com.example.smdemo

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.ibrahimalqosry.smartmaintenance.SmartMaintenance

class InvoicesActivity : Activity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 40) }
        setContentView(ScrollView(this).apply { addView(list) })
        render()
    }

    private fun render() {
        list.removeAllViews()
        val shop = ShopDb.get(this)
        for (i in shop.all()) {
            list.addView(TextView(this).apply { textSize = 16f; text = "${i.ref} · ${i.customer}\n${"%.2f".format(i.total)} · ${i.status}" })
            if (i.status != "posted") list.addView(Button(this).apply {
                text = "Post ${i.ref}"
                setOnClickListener {
                    SmartMaintenance.step("Tapped Post ${i.ref}", type = "tap")
                    // The demo's server always refuses: the error goes to Care with the steps before it
                    shop.postFailed(i.ref, "CUSTOMER_CREDIT_LIMIT")
                    SmartMaintenance.trackBusinessEvent("PostInvoice", module = "Sales", errorCode = "CUSTOMER_CREDIT_LIMIT",
                        message = "Posting ${i.ref} was refused: credit limit reached", context = mapOf("ref" to i.ref))
                    SmartMaintenance.instance?.flush()
                    render()
                }
            })
        }
    }
}
```

## Try it

1. In QosriStudio, **Care → Apps & customers**: copy the app key and the customer code.
2. Run the app, paste them, and tap **Start**.
3. **Sign in as a test user**, **Report an error**, and **Post** an invoice: each shows in **Care → Incidents** with
   the device, the user and the steps before it.
4. **Get help**: tick what support may do (including the two screen options) and read the code. In Care, type it and
   **Take the session**; in the app tap **Allow**. Support can now:
   - run **Read local data** with `{"queryId":"unsent_invoices"}`;
   - **Create a backup**, then **Open in DB Studio**;
   - **Watch the screen**: the PIN field is black, and the red banner with **Stop** shows in the app.
