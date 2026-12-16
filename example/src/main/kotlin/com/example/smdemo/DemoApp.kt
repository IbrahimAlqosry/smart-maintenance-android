package com.example.smdemo

import android.app.Application
import android.content.Context
import io.github.ibrahimalqosry.smartmaintenance.SmConfig
import io.github.ibrahimalqosry.smartmaintenance.SmEnrol
import io.github.ibrahimalqosry.smartmaintenance.SmHealth
import io.github.ibrahimalqosry.smartmaintenance.SmartMaintenance
import io.github.ibrahimalqosry.smartmaintenance.android.SmartMaintenanceAndroid
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Starts Care once for the whole app, as soon as the demo is set up. */
class DemoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        startCare(this)
    }

    companion object {
        const val SERVER = "https://qosristudio-site.vercel.app/api/sm"

        fun prefs(c: Context) = c.getSharedPreferences("demo", Context.MODE_PRIVATE)

        /** Starts the SDK once the demo is set up (app key + customer code). Safe to call again: it returns the running one. */
        fun startCare(app: Application): SmartMaintenance? {
            val p = prefs(app)
            val appKey = p.getString("appKey", null)?.takeIf { it.isNotBlank() } ?: return null
            val tenant = p.getString("tenant", null)?.takeIf { it.isNotBlank() } ?: return null
            val shop = ShopDb.get(app)
            val (version, build) = SmartMaintenanceAndroid.appVersion(app)
            val sm = SmartMaintenanceAndroid.start(app, SmConfig(
                baseUrl = SERVER,
                platform = "android",
                // Normally YOUR backend returns this token after the user signs in. The demo asks Care directly with
                // the app key, which a real app must never ship.
                enrol = SmEnrol { enrolToken(appKey, tenant) },
                mode = "offline",
                version = version,
                build = build,
                // What support may ask for in a help session (the user still ticks each one):
                // health, logs, the approved queries, a backup for DB Studio, and seeing / using the screen
                capabilities = listOf("GET_APP_HEALTH", "GET_LOGS", "QUERY_LOCAL_DATA", "CREATE_BACKUP", "DB_SCHEMA", "DB_ROWS", "DB_SELECT", "DB_WRITE", "DB_EXEC", "SCREEN_VIEW", "SCREEN_CONTROL"),
                localData = ShopData(app),
                health = SmHealth { mapOf("invoices" to shop.count(), "unsent" to shop.unsent().size) },
                deviceName = p.getString("deviceName", null)?.takeIf { it.isNotBlank() },
                serial = p.getString("serial", null)?.takeIf { it.isNotBlank() },
                deviceDetails = p.getString("branch", null)?.takeIf { it.isNotBlank() }?.let { mapOf("branch" to it) },
            ))
            // The user signed in last time: Care shows them again on errors and sessions
            p.getString("user.id", null)?.let { id ->
                SmartMaintenance.setUser(id, p.getString("user.name", null), p.getString("user.role", null)?.takeIf { it.isNotBlank() }?.let { mapOf("role" to it) })
            }
            return sm
        }

        /**
         * Asks Care for an enrolment token with the app key. PILOT ONLY: a real app never holds the app key; its own
         * backend calls enroll_token and hands the token to the app. Blocking: call it off the main thread.
         */
        fun enrolToken(appKey: String, tenant: String): String? = try {
            val c = URL("$SERVER/enroll_token").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("X-SM-App-Key", appKey)
            c.outputStream.use { it.write(JSONObject(mapOf("tenantCode" to tenant)).toString().toByteArray()) }
            if (c.responseCode == 200) JSONObject(c.inputStream.bufferedReader().readText()).optString("token").ifBlank { null } else null
        } catch (_: Exception) {
            null
        }
    }
}
