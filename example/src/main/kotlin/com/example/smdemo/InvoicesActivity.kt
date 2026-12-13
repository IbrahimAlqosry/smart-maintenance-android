package com.example.smdemo

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import io.github.ibrahimalqosry.smartmaintenance.SmartMaintenance
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A second screen, so an error's steps show screens as well as taps. Posting fails on purpose. */
class InvoicesActivity : Activity() {
    private lateinit var list: LinearLayout
    private var status = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        val (page, column) = Ui.page(this)
        list = column
        setContentView(page)
        render()
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun render() {
        list.removeAllViews()
        list.addView(Ui.text(this, "Post an invoice: it fails on purpose, and Care shows the screens and taps before it.", 15f))
        list.addView(Ui.gap(this, 12))
        if (status.isNotEmpty()) list.addView(Ui.note(this, status))
        for (i in ShopDb.get(this).all()) {
            val chip = Ui.chip(this, i.status, when (i.status) {
                "posted" -> Ui.GREEN_SOFT
                "failed" -> Ui.RED_SOFT
                else -> Ui.AMBER_SOFT
            })
            val right = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(chip)
                if (i.status != "posted") {
                    addView(Ui.gap(context, 6))
                    addView(Ui.button(context, "Post") { post(i.ref) })
                }
            }
            list.addView(Ui.card(this).apply {
                addView(Ui.row(context, "🧾", "${i.ref} · ${i.customer}", String.format(Locale.US, "%,.2f", i.total), trailing = right))
            })
        }
    }

    private fun post(ref: String) {
        SmartMaintenance.step("Post invoice $ref", type = "tap", data = mapOf("invoice" to ref))
        SmartMaintenance.step("POST /api/invoices/$ref/post → 500", type = "http", data = mapOf("ms" to 812))
        ShopDb.get(this).postFailed(ref, "DEMO_TAX_RATE_MISSING") // the copy support opens shows it as failed, with the attempt
        SmartMaintenance.trackBusinessEvent(
            "post_invoice",
            module = "sales",
            errorCode = "DEMO_TAX_RATE_MISSING",
            message = "Demo: the tax office rejected invoice $ref",
            context = mapOf("documentRef" to ref),
        )
        status = "Sending…"
        render()
        val sm = SmartMaintenance.instance ?: return
        Thread {
            val ok = try { sm.flush().get(20, TimeUnit.SECONDS); true } catch (_: Exception) { false }
            runOnUiThread {
                status = if (ok) "Sent. The incident in Care shows the steps that led here." else "Not sent yet (offline?). The SDK keeps it and tries again."
                render()
            }
        }.start()
    }
}
