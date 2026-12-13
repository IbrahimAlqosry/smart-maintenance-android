package com.example.smdemo

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Small helpers for the demo's screens: cards, rows and buttons drawn in code (no layouts or libraries needed). */
object Ui {
    const val TEAL = 0xFF0D9488.toInt()
    const val TEAL_SOFT = 0xFFE3F5F2.toInt()
    const val PAGE = 0xFFF3F5F9.toInt()
    const val CARD = 0xFFFFFFFF.toInt()
    const val TEXT = 0xFF1F2937.toInt()
    const val MUTED = 0xFF6B7280.toInt()
    const val LINE = 0xFFD9DEE7.toInt()
    const val RED = 0xFFDC2626.toInt()
    const val AMBER_SOFT = 0xFFFEF3C7.toInt()
    const val GREEN_SOFT = 0xFFDCFCE7.toInt()
    const val RED_SOFT = 0xFFFEE2E2.toInt()

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    private fun rounded(c: Context, color: Int, radius: Int = 16, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(c, radius).toFloat()
        stroke?.let { setStroke(dp(c, 1), it) }
    }

    private fun pressable(c: Context, content: Drawable, radius: Int = 16): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x22000000), content, rounded(c, 0xFF000000.toInt(), radius))

    /** The scrolling page and the column that holds its content. */
    fun page(c: Context): Pair<ScrollView, LinearLayout> {
        val column = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 24))
        }
        return ScrollView(c).apply { setBackgroundColor(PAGE); addView(column) } to column
    }

    fun text(c: Context, s: CharSequence, size: Float = 15f, color: Int = TEXT, bold: Boolean = false) = TextView(c).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.15f)
    }

    /** A white card with rounded corners; add rows or text to it. */
    fun card(c: Context, color: Int = CARD) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(c, color, stroke = if (color == CARD) LINE else null)
        setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(c, 10) }
    }

    /** A short message card (what just happened), tinted. */
    fun note(c: Context, s: String, color: Int = TEAL_SOFT) = card(c, color).apply {
        addView(text(c, s, 14f).apply { setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10)) })
    }

    /** An icon in a soft circle, a title and a subtitle, and an optional view on the right. Tappable when [onClick] is set. */
    fun row(c: Context, icon: String, title: String, subtitle: String, trailing: View? = null, onClick: (() -> Unit)? = null) =
        LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12))
            addView(TextView(c).apply {
                text = icon
                textSize = 20f
                gravity = Gravity.CENTER
                background = rounded(c, TEAL_SOFT, radius = 20)
            }, LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)).apply { marginEnd = dp(c, 12) })
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(c, title, 16f, bold = true))
                addView(text(c, subtitle, 13f, MUTED))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            trailing?.let { addView(it) }
            if (onClick != null) {
                isClickable = true
                background = pressable(c, rounded(c, 0x00000000))
                setOnClickListener { onClick() }
            }
        }

    fun button(c: Context, title: String, filled: Boolean = true, onClick: () -> Unit) = Button(c).apply {
        text = title
        isAllCaps = false
        textSize = 15f
        setTextColor(if (filled) CARD else TEAL)
        background = pressable(c, rounded(c, if (filled) TEAL else TEAL_SOFT, radius = 22), radius = 22)
        stateListAnimator = null
        minHeight = dp(c, 44)
        setPadding(dp(c, 18), 0, dp(c, 18), 0)
        setOnClickListener { onClick() }
    }

    fun field(c: Context, hint: String, value: String? = null, password: Boolean = false, number: Boolean = false) = EditText(c).apply {
        this.hint = hint
        setText(value ?: "")
        textSize = 15f
        setTextColor(TEXT)
        background = rounded(c, CARD, radius = 12, stroke = LINE)
        setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
        inputType = when {
            password && number -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else -> InputType.TYPE_CLASS_TEXT
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(c, 10) }
    }

    /** A small coloured label, like "draft" or "posted". */
    fun chip(c: Context, s: String, color: Int) = text(c, s, 12f, TEXT, bold = true).apply {
        background = rounded(c, color, radius = 10)
        setPadding(dp(c, 10), dp(c, 3), dp(c, 10), dp(c, 3))
    }

    fun gap(c: Context, height: Int = 8) = View(c).apply { layoutParams = LinearLayout.LayoutParams(1, dp(c, height)) }
}
