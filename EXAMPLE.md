# Example: a native Android test app

A Kotlin app that tries every Care feature, like the Flutter demo app. **The whole project is in [`example/`](example/)**:
open this repo in Android Studio and run the **example** configuration, or install the ready APK (below).

What it has:
- **Setup:** the app key and customer code (checked with the server), and optional device name, serial and branch;
- **a test user** to sign in and out, with a PIN field support never sees;
- **errors:** a caught error, a business failure and an uncaught crash;
- **an invoices screen** on the app's own SQLite database: posting fails on purpose; support can run approved checks on
  it and open a backup in DB Studio;
- **Get help**, including watching and controlling the screen.

**Ready APK:** every push builds it. On GitHub: **Actions → CI → the latest run → Artifacts → `sm-demo-android`**
(unzip it, then install `example-release.apk`).

**Build it yourself:** `./gradlew :example:assembleDebug` (needs the Android SDK), or **Run** in Android Studio.

The project builds against this repo's SDK source. In your own app, use the published library instead:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement { repositories { google(); mavenCentral(); maven("https://jitpack.io") } }

// app/build.gradle.kts
implementation("com.github.IbrahimAlqosry.smart-maintenance-android:smart-maintenance:0.4.0")
```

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

## The files

| File | What it shows |
|---|---|
| [`example/build.gradle.kts`](example/build.gradle.kts) | The app module (minSdk 26) and the SDK dependency |
| [`AndroidManifest.xml`](example/src/main/AndroidManifest.xml) | `INTERNET`, the `Application` class, two activities |
| [`DemoApp.kt`](example/src/main/kotlin/com/example/smdemo/DemoApp.kt) | Starts Care once for the whole app: `SmConfig`, enrolment, the capabilities (screen sharing included), local data, health, device data; signs the saved test user back in |
| [`ShopDb.kt`](example/src/main/kotlin/com/example/smdemo/ShopDb.kt) | The app's SQLite database, and `ShopData` (`SmSqliteBackup`): the approved checks `unsent_invoices` and `invoice_count`, and the backup for DB Studio |
| [`MainActivity.kt`](example/src/main/kotlin/com/example/smdemo/MainActivity.kt) | Setup (then `attach(this)` for screen sharing), the test user (`setUser` / `clearUser`, the PIN field), the error buttons (`capture`, `trackBusinessEvent`, a crash), steps, and **Get help** (`SmHelp.show`) |
| [`InvoicesActivity.kt`](example/src/main/kotlin/com/example/smdemo/InvoicesActivity.kt) | A second screen (a step by itself); **Post** fails with steps (`tap`, `http`) and a business error |
| [`Ui.kt`](example/src/main/kotlin/com/example/smdemo/Ui.kt) | Cards, rows and buttons drawn in code (no layouts or libraries): not part of Care |
| [`DemoAppTest.kt`](example/src/test/kotlin/com/example/smdemo/DemoAppTest.kt) | Robolectric: the setup screen, the invoices screen, and support's checks |

The key lines, in `DemoApp.kt`:

```kotlin
SmartMaintenanceAndroid.start(app, SmConfig(
    baseUrl = "https://qosristudio-site.vercel.app/api/sm",
    platform = "android",
    enrol = SmEnrol { enrolToken(appKey, tenant) },   // pilot only: a real app gets the token from its backend
    capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "QUERY_LOCAL_DATA", "CREATE_BACKUP", "SCREEN_VIEW", "SCREEN_CONTROL"),
    localData = ShopData(app),
    // …version, health, device name, serial, branch
))
```

and in `MainActivity.kt`, after Care starts from the setup screen:

```kotlin
(SmartMaintenance.instance?.screenHost as? SmScreenAndroid)?.attach(this)
```

## Try it

1. In QosriStudio, **Care → Apps & customers**: copy the app key and the customer code.
2. Run the app (or install the APK), paste them, and tap **Start**. Optionally give the device a name, serial and branch.
3. **Sign in**, **Report an error**, **Report a business failure**, **Cause an uncaught error** (open the app again), and
   **Post** an invoice on the invoices screen: each shows in **Care → Incidents** with
   the device, the user and the steps before it.
4. **Get help**: tick what support may do (including the two screen options) and read the code. In Care, type it and
   **Take the session**; in the app tap **Allow**. Support can now:
   - run **Read local data** with `{"queryId":"unsent_invoices"}`;
   - **Create a backup**, then **Open in DB Studio**;
   - **Watch the screen**: the PIN field is black, and the red banner with **Stop** shows in the app.
