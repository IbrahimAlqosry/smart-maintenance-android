// The Android side: SQLite storage, Keystore-protected secrets and the one-line start.
package io.github.ibrahimalqosry.smartmaintenance.android

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import io.github.ibrahimalqosry.smartmaintenance.SmConfig
import io.github.ibrahimalqosry.smartmaintenance.SmHttp
import io.github.ibrahimalqosry.smartmaintenance.SmSecrets
import io.github.ibrahimalqosry.smartmaintenance.SmSql
import io.github.ibrahimalqosry.smartmaintenance.SmStore
import io.github.ibrahimalqosry.smartmaintenance.SmartMaintenance
import io.github.ibrahimalqosry.smartmaintenance.UrlConnectionHttp
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SmartMaintenanceAndroid {
    /**
     * Starts Smart Maintenance with Android storage. Call it once, from `Application.onCreate()`. Never throws: on any
     * problem it returns null and the app carries on.
     */
    @JvmStatic
    @JvmOverloads
    fun start(context: Context, config: SmConfig, http: SmHttp = UrlConnectionHttp): SmartMaintenance? {
        SmartMaintenance.instance?.let { return it }
        return try {
            val app = context.applicationContext
            val store = SmStore(AndroidSql(app, "smart_maintenance.db"), config.queueBytes)
            SmartMaintenance.start(config, store, AndroidSecrets(app), http, deviceOf(app))?.also { sm ->
                // Screen sharing in help sessions, when the app offers it (SCREEN_VIEW / SCREEN_CONTROL)
                if ("SCREEN_VIEW" in config.capabilities && app is Application) sm.screenHost = SmScreenAndroid(app)
                // Each screen the user opens is a step (the activity's class name, never what's on it)
                (app as? Application)?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityResumed(a: Activity) = sm.addStep("screen", a.javaClass.simpleName)
                    override fun onActivityCreated(a: Activity, b: Bundle?) {}
                    override fun onActivityStarted(a: Activity) {}
                    override fun onActivityPaused(a: Activity) {}
                    override fun onActivityStopped(a: Activity) {}
                    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
                    override fun onActivityDestroyed(a: Activity) {}
                })
            }
        } catch (e: Exception) {
            Log.w("SmartMaintenance", "did not start: $e")
            null
        }
    }

    /**
     * What Care shows about this phone: its name (from Settings, Android 7.1 and later), maker, model and Android
     * version. No hardware ids: Android 10 and later doesn't give apps the serial ([SmConfig.serial] is the app's own).
     */
    @JvmStatic
    fun deviceOf(context: Context): Map<String, String> = buildMap {
        runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { put("name", it) }
        Build.MANUFACTURER?.takeIf { it.isNotBlank() }?.let { put("manufacturer", it.replaceFirstChar { c -> c.uppercase() }) }
        Build.MODEL?.takeIf { it.isNotBlank() }?.let { put("model", it) }
        put("os", "Android")
        Build.VERSION.RELEASE?.let { put("osVersion", it) }
    }

    /** The app's versionName and versionCode, for [SmConfig.version] and [SmConfig.build]. */
    @JvmStatic
    fun appVersion(context: Context): Pair<String?, String?> = try {
        val p = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()
        p.versionName to code.toString()
    } catch (_: Exception) {
        null to null
    }
}

/** Android's SQLite behind the SDK's small SQL interface. */
class AndroidSql(context: Context, name: String?) : SmSql {
    private val helper = object : SQLiteOpenHelper(context, name, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {} // SmStore creates its tables
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
    private val db: SQLiteDatabase = helper.writableDatabase
    private var lastChanges = 0

    private fun bind(args: List<Any?>): Array<Any?> = args.map {
        when (it) {
            null, is String, is Long, is Double, is ByteArray -> it
            is Int -> it.toLong()
            is Number -> it.toLong()
            else -> it.toString()
        }
    }.toTypedArray()

    @Synchronized
    override fun exec(sql: String, args: List<Any?>) {
        val st = db.compileStatement(sql)
        try {
            bind(args).forEachIndexed { i, v ->
                when (v) {
                    null -> st.bindNull(i + 1)
                    is Long -> st.bindLong(i + 1, v)
                    is Double -> st.bindDouble(i + 1, v)
                    is ByteArray -> st.bindBlob(i + 1, v)
                    else -> st.bindString(i + 1, v.toString())
                }
            }
            val verb = sql.trimStart().substringBefore(' ').uppercase()
            lastChanges = when (verb) {
                "INSERT" -> if (st.executeInsert() == -1L) 0 else 1
                "UPDATE", "DELETE" -> st.executeUpdateDelete()
                else -> {
                    st.execute()
                    0
                }
            }
        } finally {
            st.close()
        }
    }

    @Synchronized
    override fun query(sql: String, args: List<Any?>): List<Map<String, Any?>> {
        val c = db.rawQuery(sql, bind(args).map { it?.toString() }.toTypedArray())
        c.use {
            val out = ArrayList<Map<String, Any?>>()
            while (c.moveToNext()) {
                val row = LinkedHashMap<String, Any?>()
                for (i in 0 until c.columnCount) {
                    row[c.getColumnName(i)] = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> c.getString(i)
                    }
                }
                out.add(row)
            }
            return out
        }
    }

    @Synchronized
    override fun changes(): Int = lastChanges

    @Synchronized
    override fun <T> transaction(body: () -> T): T {
        db.beginTransaction()
        try {
            val r = body()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    override fun close() = helper.close()
}

/**
 * The installation id and token, encrypted with an AES key that never leaves the Android Keystore. If the Keystore
 * can't be used on a device, values stay in the app's private storage only.
 */
class AndroidSecrets(context: Context) : SmSecrets {
    private val prefs: SharedPreferences = context.getSharedPreferences("smart_maintenance", Context.MODE_PRIVATE)
    private val alias = "smart_maintenance"

    private fun key(): SecretKey? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    } catch (_: Exception) {
        null
    }

    @Synchronized
    override fun read(key: String): String? {
        val v = prefs.getString("sm.$key", null) ?: return null
        if (v.startsWith("p:")) return v.substring(2)
        if (!v.startsWith("k:")) return null
        return try {
            val raw = Base64.decode(v.substring(2), Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key() ?: return null, GCMParameterSpec(128, raw, 0, 12))
            String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        } catch (_: Exception) {
            null // the key was lost (for example after a restore to a new phone): the SDK enrols again
        }
    }

    @Synchronized
    override fun write(key: String, value: String) {
        val k = key()
        val stored = if (k == null) {
            "p:$value"
        } else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, k)
            "k:" + Base64.encodeToString(c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }
        prefs.edit().putString("sm.$key", stored).apply()
    }

    @Synchronized
    override fun delete(key: String) {
        prefs.edit().remove("sm.$key").apply()
    }
}
