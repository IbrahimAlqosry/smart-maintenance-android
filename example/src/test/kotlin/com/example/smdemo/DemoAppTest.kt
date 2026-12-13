package com.example.smdemo

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DemoAppTest {
    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    fun `the first run asks for the app key and customer code`() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val shown = texts(a.window.decorView)
        assertTrue(shown.toString(), shown.any { it.startsWith("In QosriStudio, open Care") })
        assertTrue(shown.contains("Start"))
        assertEquals("Set up the demo", a.title.toString())
    }

    @Test
    fun `the invoices screen lists the shop's invoices with Post on the unposted ones`() {
        val a = Robolectric.buildActivity(InvoicesActivity::class.java).setup().get()
        val shown = texts(a.window.decorView)
        assertEquals(5, shown.count { it.startsWith("INV-") })
        assertEquals(3, shown.count { it == "Post" })
    }

    @Test
    fun `support's approved checks read references only, and an unknown id lists the known ones`() {
        val app = RuntimeEnvironment.getApplication()
        ShopDb.get(app).count() // creates the database with its sample invoices
        val data = ShopData(app)
        val unsent = data.query("unsent_invoices", emptyMap())
        assertEquals(mapOf("count" to 3, "refs" to listOf("INV-1003", "INV-1004", "INV-1005")), unsent.result)
        assertEquals(mapOf("count" to 5), data.query("invoice_count", emptyMap()).result)
        val unknown = data.query("pending_invoices", emptyMap())
        assertEquals("UNKNOWN_QUERY", unknown.code)
        assertEquals(mapOf("queries" to listOf("unsent_invoices", "invoice_count")), unknown.result)
    }
}
