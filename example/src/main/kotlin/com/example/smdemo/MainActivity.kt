package com.example.smdemo

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import io.github.ibrahimalqosry.smartmaintenance.SmTexts
import io.github.ibrahimalqosry.smartmaintenance.SmartMaintenance
import io.github.ibrahimalqosry.smartmaintenance.android.SmBannerOptions
import io.github.ibrahimalqosry.smartmaintenance.android.SmHelp
import io.github.ibrahimalqosry.smartmaintenance.android.SmScreenAndroid
import java.util.concurrent.TimeUnit

/** The home screen: who and which device, the local database, and a button for each Care feature. First run: setup. */
class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private var status = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (page, column) = Ui.page(this)
        list = column
        setContentView(page)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        list.removeAllViews()
        val sm = SmartMaintenance.instance ?: return setup()
        title = "Smart Maintenance demo"
        val p = DemoApp.prefs(this)

        list.addView(Ui.text(this, "Try each button, then look at Care in QosriStudio.", 16f))
        list.addView(Ui.gap(this, 12))
        // What just happened, at the top where it's seen
        if (status.isNotEmpty()) list.addView(Ui.note(this, status))

        // Who and which device: what Care shows next to each error
        list.addView(Ui.card(this).apply {
            val userId = p.getString("user.id", null)
            if (userId == null) {
                addView(Ui.row(context, "👤", "Nobody signed in", "Sign in as a test user: Care then shows who hit each error",
                    trailing = Ui.button(context, "Sign in", filled = false) { tapped("Sign in"); signIn() }))
            } else {
                val role = p.getString("user.role", "")!!
                addView(Ui.row(context, "👤", p.getString("user.name", "")!!, listOfNotNull("id $userId", role.takeIf { it.isNotBlank() }?.let { "role: $it" }).joinToString(" · "),
                    trailing = Ui.button(context, "Sign out", filled = false) { tapped("Sign out"); signOut() }))
            }
            val device = listOf("deviceName", "serial", "branch").mapNotNull { p.getString(it, null)?.takeIf { v -> v.isNotBlank() } }
            addView(Ui.row(context, "📱", "This device",
                if (device.isEmpty()) "Name, maker, model and system are sent by the SDK" else "${device.joinToString(" · ")} · plus maker, model and system"))
        })

        list.addView(Ui.card(this).apply {
            addView(Ui.row(context, "💾", "Local database: ${ShopDb.get(context).count()} invoices",
                "Support can open a read-only copy in DB Studio: tap Get help and tick \"Take a backup of the local data\""))
        })

        action("📄", "Open the invoices screen", "A second screen: opening it is a step") {
            startActivity(Intent(this, InvoicesActivity::class.java))
        }
        action("❗", "Report an error", "A caught error, blocking the user") { reportError() }
        action("📋", "Report a business failure", "No exception: a closed posting period") { reportBusiness() }
        action("⚡", "Cause an uncaught error", "The app closes; the SDK sends the crash when it opens again") { crash() }
        action("💬", "Get help", "Ask support, read them the code, then Allow") {
            // The user ticks what support may do (including seeing and using this app's screen) and gets a code
            SmHelp.show(this)
        }
        // The SDK's words follow the app's language; try the four built in
        action("🌐", "Language: ${SmTexts.current.language}", "Get help and the banner in English, Arabic, Spanish or French") {
            val next = SmTexts.LANGUAGES[(SmTexts.LANGUAGES.indexOf(SmTexts.current.language) + 1) % SmTexts.LANGUAGES.size]
            SmTexts.use(next)
            render()
        }
        // Where the "Support can see this app" banner sits; the user can also drag it and tap it to shrink it
        val top = SmScreenAndroid.banner.position == SmBannerOptions.Position.TOP
        action("📍", "Banner: ${if (top) "top" else "bottom"}", "Tap to move the screen-sharing banner") {
            SmScreenAndroid.banner.position = if (top) SmBannerOptions.Position.BOTTOM else SmBannerOptions.Position.TOP
            render()
        }

        list.addView(Ui.gap(this, 8))
        list.addView(Ui.text(this, "Care is running · installation ${sm.installationId.take(8)}…\nOffers: ${sm.capabilities.joinToString()}", 12f, Ui.MUTED))
        list.addView(Ui.gap(this, 8))
        list.addView(Ui.button(this, "Start again", filled = false) { startAgain() })
    }

    private fun action(icon: String, title: String, subtitle: String, onClick: () -> Unit) {
        list.addView(Ui.card(this).apply {
            addView(Ui.row(context, icon, title, subtitle) { tapped(title); onClick() })
        })
    }

    /** Each tap is a step: Care shows the last steps before an error. */
    private fun tapped(title: String) = SmartMaintenance.step("Tapped \"$title\"", type = "tap")

    private fun say(s: String) {
        status = s
        render()
    }

    /** Sends what's queued now (normally the SDK sends by itself in the background) and says when it's done. */
    private fun sendNow(after: String = "Sent. Look in Care → Incidents.") {
        say("Sending…")
        val sm = SmartMaintenance.instance ?: return
        Thread {
            val ok = try { sm.flush().get(20, TimeUnit.SECONDS); true } catch (_: Exception) { false }
            runOnUiThread { say(if (ok) after else "Not sent yet (offline?). The SDK keeps it and tries again.") }
        }.start()
    }

    private fun reportError() {
        SmartMaintenance.step("Save invoice INV-1001", type = "tap")
        try {
            throw IllegalStateException("Demo: invoice total does not match its lines")
        } catch (e: Exception) {
            SmartMaintenance.capture(
                e,
                module = "sales",
                operation = "invoice_save",
                errorCode = "DEMO_TOTAL",
                businessImpact = "blocking",
                context = mapOf("documentRef" to "INV-1001", "password" to "this is removed before sending"),
            )
        }
        SmartMaintenance.log("Demo error reported from the home screen")
        sendNow()
    }

    private fun reportBusiness() {
        SmartMaintenance.step("Post to the ledger", type = "tap")
        SmartMaintenance.trackBusinessEvent(
            "posting",
            module = "accounting",
            errorCode = "DEMO_PERIOD_LOCKED",
            message = "Demo: the posting period is closed",
            businessImpact = "degraded",
        )
        sendNow()
    }

    private fun crash() {
        say("The app closes now. Open it again: the SDK sends the crash then.")
        // An uncaught error: the SDK records it before the app closes
        Handler(Looper.getMainLooper()).postDelayed({ throw RuntimeException("Demo: uncaught error") }, 1200)
    }

    /** Who is signed in, as support sees them. The PIN is never sent, and shows black in support's picture of the screen. */
    private fun signIn() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 12), Ui.dp(context, 20), 0)
        }
        val id = Ui.field(this, "User id", "42")
        val name = Ui.field(this, "Name", "Mona Adel")
        val role = Ui.field(this, "Role (optional)", "Cashier")
        val pin = Ui.field(this, "PIN (hidden from support)", password = true, number = true)
        listOf(id, name, role, pin).forEach { box.addView(it) }
        AlertDialog.Builder(this).setTitle("Sign in as a test user").setView(box)
            .setPositiveButton("Sign in") { _, _ ->
                val user = name.text.toString().trim()
                val r = role.text.toString().trim()
                // Tell the SDK who is signed in: Care shows them on the installation and on every error from now on
                SmartMaintenance.setUser(id.text.toString().trim(), user, r.takeIf { it.isNotBlank() }?.let { mapOf("role" to it) })
                SmartMaintenance.step("Signed in", type = "state")
                DemoApp.prefs(this).edit().putString("user.id", id.text.toString().trim()).putString("user.name", user)
                    .putString("user.role", r).apply()
                say("Signed in as $user. Errors from now on carry this user.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun signOut() {
        SmartMaintenance.clearUser()
        SmartMaintenance.step("Signed out", type = "state")
        DemoApp.prefs(this).edit().remove("user.id").remove("user.name").remove("user.role").apply()
        say("Signed out. Errors from now on carry no user.")
    }

    private fun startAgain() {
        SmartMaintenance.instance?.let { it.signOut(); it.close() }
        DemoApp.prefs(this).edit().clear().apply()
        status = ""
        render()
    }

    // ---------------------------------------------------------------- first run: setup

    /** The app key and customer code from Care → Apps & customers, and optional device data. */
    private fun setup() {
        title = "Set up the demo"
        val p = DemoApp.prefs(this)
        list.addView(Ui.text(this, "In QosriStudio, open Care → Apps, add an app and a customer, and copy the app key here.", 15f))
        list.addView(Ui.gap(this, 6))
        list.addView(Ui.text(this, "Pilot only: a real app never holds the app key. Its own backend asks for the token.", 13f, Ui.MUTED))
        list.addView(Ui.gap(this, 16))
        val key = Ui.field(this, "App key (smk_…)", p.getString("appKey", "")).also { list.addView(it) }
        val tenant = Ui.field(this, "Customer code", p.getString("tenant", "")).also { list.addView(it) }
        list.addView(Ui.gap(this, 6))
        list.addView(Ui.text(this, "This device (optional)", 14f, bold = true))
        list.addView(Ui.gap(this, 6))
        val name = Ui.field(this, "Device name, like Front desk tablet", p.getString("deviceName", "")).also { list.addView(it) }
        val serial = Ui.field(this, "Serial or asset tag, like ASSET-00417", p.getString("serial", "")).also { list.addView(it) }
        val branch = Ui.field(this, "Branch, like Aden", p.getString("branch", "")).also { list.addView(it) }
        val error = Ui.text(this, "", 14f, Ui.RED).also { list.addView(it) }
        list.addView(Ui.gap(this, 8))
        list.addView(Ui.button(this, "Start") {
            val k = key.text.toString().trim()
            val t = tenant.text.toString().trim().uppercase()
            if (!k.startsWith("smk_") || t.isEmpty()) {
                error.text = "Enter the app key (starts with smk_) and a customer code."
                return@button
            }
            error.text = "Checking…"
            // Check both with the server first, so a typo shows here and not later
            Thread {
                val token = DemoApp.enrolToken(k, t)
                runOnUiThread {
                    if (token == null) {
                        error.text = "The server did not accept this app key and customer code. Check both in Care → Apps."
                        return@runOnUiThread
                    }
                    p.edit().putString("appKey", k).putString("tenant", t)
                        .putString("deviceName", name.text.toString().trim()).putString("serial", serial.text.toString().trim())
                        .putString("branch", branch.text.toString().trim()).apply()
                    DemoApp.startCare(application)
                    // Care started from this screen, which is already open: let screen sharing see it.
                    // (Activities opened from now on are followed by themselves.)
                    (SmartMaintenance.instance?.screenHost as? SmScreenAndroid)?.attach(this)
                    status = "Care is running. Try each button."
                    render()
                }
            }.start()
        })
    }
}
