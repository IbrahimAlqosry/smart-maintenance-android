// The ready-made "Get help" dialog: the user picks what support may do, reads the code, sees who took it, and taps
// Allow or Stop. A Stop button stays visible the whole time. Built in code, so the library needs no resources.
package io.github.ibrahimalqosry.smartmaintenance.android

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.ibrahimalqosry.smartmaintenance.SmTexts
import io.github.ibrahimalqosry.smartmaintenance.SmApiException
import io.github.ibrahimalqosry.smartmaintenance.SmSession
import io.github.ibrahimalqosry.smartmaintenance.SmSessionListener
import io.github.ibrahimalqosry.smartmaintenance.SmartMaintenance
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object SmHelp {
    /** Opens the "Get help" dialog. Shows a short message instead if the SDK isn't running. */
    @JvmStatic
    @JvmOverloads
    fun show(activity: Activity, minutes: List<Int> = listOf(15, 30, 60)) {
        val sm = SmartMaintenance.instance
        if (sm == null) {
            Toast.makeText(activity, SmTexts.current.unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        SmHelpDialog(activity, sm, minutes).show()
    }
}

class SmHelpDialog(
    private val activity: Activity,
    private val sm: SmartMaintenance,
    private val minuteChoices: List<Int> = listOf(15, 30, 60),
) : Dialog(activity) {
    private val main = Handler(Looper.getMainLooper())
    private val offered = sm.offeredScopes()
    private val t get() = SmTexts.current
    private val chosen = offered.filter { it == "health.read" || it == "logs.read" }.toMutableSet()
    private var minutes = if (30 in minuteChoices) 30 else minuteChoices.first()
    private var consent: MutableSet<String>? = null
    private var busy = false
    private var error: String? = null
    private var sawOpen = false // an old, ended session isn't shown; one that ends while this is open is
    private val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val listener = SmSessionListener { main.post { render() } }

    private val red = Color.parseColor("#C62828")
    private val accent = Color.parseColor("#3D5AFE")

    init {
        setTitle(t.getHelp)
        val pad = dp(24)
        body.setPadding(pad, pad, pad, pad)
        body.layoutDirection = if (t.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setContentView(ScrollView(activity).apply { addView(body) })
        setOnShowListener { sm.addSessionListener(listener) }
        setOnDismissListener { sm.removeSessionListener(listener) }
        render()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout((activity.resources.displayMetrics.widthPixels * 0.92).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()

    private fun text(s: String, size: Float = 15f, bold: Boolean = false, color: Int? = null, center: Boolean = false) =
        TextView(activity).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            color?.let(::setTextColor)
            if (center) gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun button(label: String, color: Int, enabled: Boolean = true, onClick: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        isEnabled = enabled && !busy
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(if (isEnabled) color else Color.LTGRAY)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        setOnClickListener { onClick() }
    }

    private fun scopeBox(scope: String, set: MutableSet<String>) = CheckBox(activity).apply {
        text = t.scope(scope)
        isChecked = scope in set
        setOnCheckedChangeListener { _, on -> if (on) set.add(scope) else set.remove(scope); render() }
    }

    private fun work(action: (done: (Exception?) -> Unit) -> Unit) {
        // One request at a time: a second tap on "Ask for help" would get a new code and cancel the one on screen
        if (busy) return
        busy = true
        error = null
        render()
        action { e ->
            main.post {
                busy = false
                error = e?.let { if (it is SmApiException) it.message else t.tryAgain }
                render()
            }
        }
    }

    private fun render() {
        body.removeAllViews()
        val s: SmSession? = sm.session
        if (s?.open == true) sawOpen = true
        when {
            s == null || (!s.open && !sawOpen) -> ask()
            s.state == "requested" -> waiting(s)
            s.state == "claimed" -> claimed(s)
            s.state == "active" -> active(s)
            else -> ended(s)
        }
        error?.let { body.addView(text(it, 14f, color = red)) }
    }

    private fun ask() {
        body.addView(text(t.askTitle, 20f, bold = true))
        body.addView(text(t.askText))
        offered.forEach { body.addView(scopeBox(it, chosen)) }
        body.addView(text(t.howLong, 14f, bold = true))
        val group = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        minuteChoices.forEach { m ->
            group.addView(RadioButton(activity).apply {
                id = View.generateViewId()
                text = t.minutes.format(m)
                isChecked = m == minutes
                setOnClickListener { minutes = m }
            })
        }
        body.addView(group)
        body.addView(button(if (busy) t.asking else t.ask, accent, chosen.isNotEmpty()) {
            work { done -> sm.requestHelp(chosen.toList(), minutes) { _, e -> done(e) } }
        })
    }

    private fun waiting(s: SmSession) {
        body.addView(text(t.codeTitle, 18f, bold = true))
        val code = s.code ?: "…"
        body.addView(text(if (code.length == 8) code.substring(0, 4) + " " + code.substring(4) else code, 36f, bold = true, center = true).apply {
            letterSpacing = 0.1f
            setTextIsSelectable(true)
            // Always left to right: on an Arabic phone "1234 5678" would otherwise show as "5678 1234"
            textDirection = View.TEXT_DIRECTION_LTR
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        })
        body.addView(text(t.codeText, 14f))
        body.addView(button(t.stop, red) { work { done -> sm.stop { _, e -> done(e) } } })
    }

    private fun claimed(s: SmSession) {
        val who = s.operatorName ?: t.support
        val set = consent ?: s.scopes.toMutableSet().also { consent = it }
        body.addView(text(t.wantsToHelp.format(who), 18f, bold = true))
        body.addView(text(t.onlyWhatYouAllow.format(s.minutes)))
        s.scopes.forEach { body.addView(scopeBox(it, set)) }
        body.addView(button(if (busy) t.allowing else t.allow, accent, set.isNotEmpty()) {
            work { done -> sm.allow(set.toList()) { _, e -> done(e) } }
        })
        body.addView(button(t.stop, red) { work { done -> sm.stop { _, e -> done(e) } } })
    }

    private fun active(s: SmSession) {
        body.addView(text(t.helping.format(s.operatorName ?: t.support), 18f, bold = true))
        // The user turns any permission on or off while support helps
        body.addView(text(t.permissions, 15f, bold = true))
        body.addView(text(t.permissionsHint, 13f))
        (sm.offeredScopes() + s.scopes.filter { it !in sm.offeredScopes() }).forEach { sc ->
            body.addView(android.widget.Switch(activity).apply {
                text = t.scope(sc)
                isChecked = sc in s.scopes
                isEnabled = !busy
                setOnCheckedChangeListener { _, on ->
                    val next = if (on) s.scopes + sc else s.scopes - sc
                    work { done -> sm.updateScopes(next) { _, e -> done(e) } }
                }
            })
        }
        s.expiresAt?.let {
            body.addView(text(t.until.format(DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(it)), 14f))
        }
        body.addView(button(t.stopNow, red) { work { done -> sm.stop { _, e -> done(e) } } })
    }

    private fun ended(s: SmSession) {
        body.addView(text(t.ended, 18f, bold = true))
        body.addView(text(if (s.state == "expired") t.timeOver else t.noLonger))
        body.addView(button(t.close, accent) { dismiss() })
    }
}
