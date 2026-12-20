// Screen sharing in a help session, for Android apps. Started by SmartMaintenanceAndroid.start when the app lists
// SCREEN_VIEW (and SCREEN_CONTROL) in its capabilities. While support watches, the SDK sends pictures of this app's
// current screen only (never other apps or the system), with password fields and masked views painted black. If the
// user also allowed control, support's taps, scrolls, typing and Back are played in the app. A banner with a Stop button
// shows the whole time support is watching.
package io.github.ibrahimalqosry.smartmaintenance.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.ibrahimalqosry.smartmaintenance.SmChange
import io.github.ibrahimalqosry.smartmaintenance.SmFrame
import io.github.ibrahimalqosry.smartmaintenance.SmScreenHost
import io.github.ibrahimalqosry.smartmaintenance.SmTexts
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SmScreenAndroid internal constructor(app: Application, private val maxWidth: Int = 540) : SmScreenHost {
    companion object {
        private val masked: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

        /**
         * How the "Support can see this app" banner looks and where it sits. Change it any time, even while it shows:
         * ```kotlin
         * SmScreenAndroid.banner.position = SmBannerOptions.Position.TOP   // away from your bottom navigation
         * SmScreenAndroid.banner.startSmall = true                         // a small pill; tapping it shows the text
         * ```
         * The words follow `SmTexts.use("ar")` (the app's language).
         */
        @JvmField val banner = SmBannerOptions()

        /** Paints this view black in the pictures support sees (card numbers, personal data...). Password fields are
         *  hidden without it. */
        @JvmStatic
        fun mask(view: View) { masked.add(view) }

        @JvmStatic
        fun unmask(view: View) { masked.remove(view) }

        internal fun isPassword(v: View): Boolean {
            if (v !is TextView) return false
            val t = v.inputType
            val cls = t and InputType.TYPE_MASK_CLASS
            val variation = t and InputType.TYPE_MASK_VARIATION
            return (cls == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
                (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) ||
                v.transformationMethod is android.text.method.PasswordTransformationMethod
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val copier by lazy { HandlerThread("sm-screen").apply { start() }.let { Handler(it.looper) } }
    @Volatile private var top: WeakReference<Activity>? = null
    private var banner_: View? = null
    private var bannerText: TextView? = null
    private var showing = false
    private var control = false
    private var onStop: Runnable? = null
    private var small: Boolean? = null // the user's choice this session (null: banner.startSmall)
    private var dragY = 0f             // how far the user moved it (kept while the session runs)
    private var dragX = 0f

    init {
        val redraw = { main.post { if (showing) top?.get()?.let { showBanner(it) } } }
        SmTexts.onChange { redraw() }
        banner.onChange = { redraw() }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                top = WeakReference(a)
                if (showing) showBanner(a)
            }
            override fun onActivityPaused(a: Activity) {
                if (top?.get() === a) top = null // in the background: nothing to show
                removeBanner()
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** For an activity already on screen when the SDK started (call from it if needed). */
    fun attach(activity: Activity) { top = WeakReference(activity) }

    private fun <T> onMain(timeoutMs: Long = 3000, body: () -> T?): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return body()
        var out: T? = null
        val done = CountDownLatch(1)
        main.post { try { out = body() } catch (_: Exception) {} finally { done.countDown() } }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        return out
    }

    // ---------------------------------------------------------------- pictures

    override fun capture(maxWidth: Int): SmFrame? {
        val widest = minOf(maxWidth, this.maxWidth)
        val prep = onMain {
            val a = top?.get() ?: return@onMain null
            val w = a.window ?: return@onMain null
            // Screens the app marked secure (FLAG_SECURE) are never captured
            if (w.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return@onMain null
            val root = w.decorView
            if (root.width == 0 || root.height == 0) return@onMain null
            Triple(a, root, masksOf(root) to typingRing(a))
        } ?: return null
        val (activity, root, marks) = prep
        val (masks, ring) = marks
        val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val got = CountDownLatch(1)
        var ok = false
        // PixelCopy reads what is really on screen (hardware bitmaps, video, Compose and maps included)
        main.post {
            try {
                PixelCopy.request(activity.window, full, { r -> ok = r == PixelCopy.SUCCESS; got.countDown() }, copier)
            } catch (_: Exception) { got.countDown() }
        }
        if (!got.await(2, TimeUnit.SECONDS) || !ok) { full.recycle(); return null }
        val black = Paint().apply { color = Color.BLACK }
        Canvas(full).apply {
            for (m in masks) drawRect(m, black)
            // The field support is typing into, outlined so they see where their text goes
            if (ring != null) {
                val d = root.resources.displayMetrics.density
                drawRoundRect(ring, 6 * d, 6 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Color.rgb(139, 123, 255) })
            }
        }
        var scale = minOf(1f, (widest - 1f) / full.width)
        repeat(2) {
            val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
            val out = ByteArrayOutputStream()
            // JPEG: several times smaller than PNG for app screens, so each picture reaches support faster
            small.compress(Bitmap.CompressFormat.JPEG, 70, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            val frame = SmFrame(b64, "image/jpeg", small.width, small.height)
            if (small !== full) small.recycle()
            if (b64.length <= 650_000) { full.recycle(); return frame }
            scale *= 0.6f // too big (a photo on screen): once more, smaller
        }
        full.recycle()
        return null
    }

    /** Where password fields and masked views are, in window pixels. */
    private fun masksOf(root: View): List<Rect> {
        val out = ArrayList<Rect>()
        val at = IntArray(2)
        fun visit(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v in masked || isPassword(v)) {
                v.getLocationInWindow(at)
                out.add(Rect(at[0] - 2, at[1] - 2, at[0] + v.width + 2, at[1] + v.height + 2))
                return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(root)
        return out
    }

    // ---------------------------------------------------------------- support's taps and typing

    // ---- support's mouse as a live finger: down, the moves as they come, up
    override val liveTouch get() = true
    private var fingerDown = 0L
    private var fingerAt: Pair<Float, Float>? = null
    private val lifter = Handler(Looper.getMainLooper())
    // If "up" never comes (support's connection dropped), lift the finger after 3 s so the app isn't left pressed
    private val liftLost = Runnable { Thread { fingerAt?.let { liftFinger(it) } }.start() }

    @Synchronized private fun liftFinger(p: Pair<Float, Float>) {
        if (fingerDown == 0L) return
        touch(fingerDown, MotionEvent.ACTION_UP, p)
        fingerDown = 0L; fingerAt = null
    }

    @Synchronized private fun finger(input: Map<String, Any?>) {
        val p = point(input) ?: return
        lifter.removeCallbacks(liftLost)
        val wait = ((input["d"] as? Number)?.toLong() ?: 0L).coerceIn(0L, 60L) // keep the pace support moved at
        when (input["p"]) {
            "down" -> {
                if (fingerDown != 0L) touch(fingerDown, MotionEvent.ACTION_UP, fingerAt ?: p)
                fingerDown = SystemClock.uptimeMillis(); fingerAt = p
                touch(fingerDown, MotionEvent.ACTION_DOWN, p)
            }
            "move" -> {
                if (fingerDown == 0L) { fingerDown = SystemClock.uptimeMillis(); touch(fingerDown, MotionEvent.ACTION_DOWN, p) }
                if (wait > 0) Thread.sleep(wait)
                touch(fingerDown, MotionEvent.ACTION_MOVE, p); fingerAt = p
            }
            "up" -> {
                if (fingerDown == 0L) return
                if (wait > 0) Thread.sleep(wait)
                if (fingerAt != p) touch(fingerDown, MotionEvent.ACTION_MOVE, p)
                touch(fingerDown, MotionEvent.ACTION_UP, p)
                fingerDown = 0L; fingerAt = null
                return
            }
        }
        lifter.postDelayed(liftLost, 3000)
    }

    override fun play(input: Map<String, Any?>) {
        when (input["t"]) {
            "touch" -> finger(input)
            "tap", "long_press" -> {
                val p = point(input) ?: return
                val down = SystemClock.uptimeMillis()
                touch(down, MotionEvent.ACTION_DOWN, p)
                Thread.sleep(if (input["t"] == "long_press") 700 else 60)
                touch(down, MotionEvent.ACTION_UP, p)
            }
            "scroll" -> {
                val p = point(input) ?: return
                val h = onMain { top?.get()?.window?.decorView?.height } ?: return
                val dy = ((input["dy"] as? Number)?.toFloat() ?: return) * h
                val down = SystemClock.uptimeMillis()
                touch(down, MotionEvent.ACTION_DOWN, p)
                val steps = 12
                for (i in 1..steps) {
                    Thread.sleep(16)
                    touch(down, MotionEvent.ACTION_MOVE, p.first to p.second + dy * i / steps)
                }
                Thread.sleep(120) // a stop, so it scrolls exactly this far
                touch(down, MotionEvent.ACTION_UP, p.first to p.second + dy)
            }
            "swipe" -> {
                // A finger drag in any direction at support's speed: pages, carousels, sliders, pull to refresh.
                // hold: press and hold first, then drag (to move an item in a list)
                val p = point(input) ?: return
                val q = point(mapOf("x" to input["x2"], "y" to input["y2"])) ?: return
                val ms = ((input["ms"] as? Number)?.toLong() ?: 300L).coerceIn(80L, 3000L)
                val down = SystemClock.uptimeMillis()
                touch(down, MotionEvent.ACTION_DOWN, p)
                if (input["hold"] == true) Thread.sleep(650)
                val steps = (ms / 16).toInt().coerceIn(5, 120)
                for (i in 1..steps) {
                    Thread.sleep(ms / steps)
                    touch(down, MotionEvent.ACTION_MOVE, p.first + (q.first - p.first) * i / steps to p.second + (q.second - p.second) * i / steps)
                }
                if (ms >= 400) Thread.sleep(80) // a slow drag stops where it ends; a quick one flings, like a finger
                touch(down, MotionEvent.ACTION_UP, q)
            }
            "text" -> {
                val text = input["text"] as? String ?: return
                onMain {
                    val a = top?.get() ?: return@onMain null
                    when (val f = focused(a)) {
                        null -> null
                        is EditText -> if (!isPassword(f) && f.isEnabled) {
                            val e = f.text
                            var s = minOf(f.selectionStart, f.selectionEnd)
                            var end = maxOf(f.selectionStart, f.selectionEnd)
                            if (s < 0) { s = e.length; end = e.length }
                            e.replace(s, end, text)
                        } else null
                        // Not an EditText (Compose, a custom view): as key presses. Mask password fields there with mask()
                        else -> KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())?.forEach { a.dispatchKeyEvent(it) }
                    }
                    popField(focused(a))
                }
            }
            "key" -> {
                val code = when (input["key"]) {
                    "back" -> KeyEvent.KEYCODE_BACK
                    "enter" -> KeyEvent.KEYCODE_ENTER
                    "backspace" -> KeyEvent.KEYCODE_DEL
                    else -> return
                }
                onMain {
                    val a = top?.get() ?: return@onMain null
                    val f = focused(a)
                    if (code != KeyEvent.KEYCODE_BACK && f != null && isPassword(f)) return@onMain null
                    if (code == KeyEvent.KEYCODE_DEL) popField(f)
                    if (code == KeyEvent.KEYCODE_DEL && f is EditText) {
                        // Straight into the text, like typing: a selection goes, else the character before the cursor
                        if (!f.isEnabled) return@onMain null
                        val e = f.text
                        var s = minOf(f.selectionStart, f.selectionEnd)
                        var end = maxOf(f.selectionStart, f.selectionEnd)
                        if (s < 0) { s = e.length; end = e.length }
                        if (s == end && s > 0) s = Character.offsetByCodePoints(e, s, -1)
                        if (s < end) e.delete(s, end)
                        Unit
                    } else if (code == KeyEvent.KEYCODE_ENTER && f is EditText && f.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0) {
                        val action = f.imeOptions and EditorInfo.IME_MASK_ACTION
                        f.onEditorAction(if (action == EditorInfo.IME_ACTION_UNSPECIFIED || action == EditorInfo.IME_ACTION_NONE) EditorInfo.IME_ACTION_DONE else action)
                    } else {
                        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                    }
                }
            }
        }
    }

    /** When support last typed, and into what: the field is scrolled into view and outlined in the pictures for 4 s. */
    @Volatile private var typedAt = 0L

    /** Brings the focused field into view (scrolling its screen if needed), so support sees what they type. */
    private fun popField(f: View?) {
        typedAt = System.currentTimeMillis()
        if (f == null) return
        f.requestRectangleOnScreen(Rect(0, 0, f.width, f.height), true)
    }

    /** The focused field's outline, in window pixels, while support is typing. */
    private fun typingRing(a: Activity): RectF? {
        if (System.currentTimeMillis() - typedAt > 4000) return null
        val f = focused(a) ?: return null
        if (!f.isShown || f.width == 0) return null
        val at = IntArray(2).also { f.getLocationInWindow(it) }
        val pad = 4 * f.resources.displayMetrics.density
        return RectF(at[0] - pad, at[1] - pad, at[0] + f.width + pad, at[1] + f.height + pad)
    }

    /** The view with the focus: the window's own answer can be null while its view tree knows (seen in tests). */
    private fun focused(a: Activity): View? = a.currentFocus ?: a.window?.decorView?.findFocus()

    private fun point(input: Map<String, Any?>): Pair<Float, Float>? {
        val x = (input["x"] as? Number)?.toFloat() ?: return null
        val y = (input["y"] as? Number)?.toFloat() ?: return null
        return onMain {
            val root = top?.get()?.window?.decorView ?: return@onMain null
            if (root.width == 0) null else x * root.width to y * root.height
        }
    }

    private fun touch(downTime: Long, action: Int, p: Pair<Float, Float>) {
        onMain {
            val a = top?.get() ?: return@onMain null
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, p.first, p.second, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            a.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    // ---------------------------------------------------------------- asking before a change to the app's data

    override fun ask(change: SmChange, timeoutMs: Long): Boolean? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null // never block the screen
        val answer = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
        val done = java.util.concurrent.CountDownLatch(1)
        var dialog: android.app.AlertDialog? = null
        main.post {
            val a = top?.get()
            if (a == null || a.isFinishing) { done.countDown(); return@post }
            val t = SmTexts.current
            val table = change.table ?: ""
            val what = when (change.op) {
                "update" -> t.changeRow.format(table)
                "insert" -> t.addRow.format(table)
                "delete" -> t.deleteRow.format(table)
                "updateMany" -> t.changeRows.format(change.count ?: 0, table)
                "deleteMany" -> t.deleteRows.format(change.count ?: 0, table)
                "truncate" -> t.emptyTable.format(table)
                else -> t.runSql
            }
            val msg = buildString {
                append(what)
                change.sql?.takeIf { it.isNotBlank() }?.let { append("\n\n").append(it.take(600)) }
                append("\n\n").append(t.backupTaken)
            }
            dialog = android.app.AlertDialog.Builder(a)
                .setTitle(t.changeTitle)
                .setMessage(msg)
                .setCancelable(false)
                .setPositiveButton(t.changeAllow) { _, _ -> answer.set(true); done.countDown() }
                .setNegativeButton(t.changeRefuse) { _, _ -> answer.set(false); done.countDown() }
                .create().also {
                    if (t.rtl) it.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
                    it.show()
                }
        }
        val answered = done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!answered) main.post { try { dialog?.dismiss() } catch (_: Exception) {} }
        return answer.get()
    }

    // ---------------------------------------------------------------- the banner

    override fun status(watching: Boolean, control: Boolean, onStop: Runnable) {
        main.post {
            this.onStop = onStop
            val changed = watching != showing || control != this.control
            showing = watching
            this.control = control
            if (!watching) { removeBanner(); small = null; dragX = 0f; dragY = 0f }
            else if (changed || banner_ == null) top?.get()?.let { showBanner(it) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBanner(a: Activity) {
        removeBanner()
        if (!banner.visible) return // the app shows its own notice (with a Stop that calls SmartMaintenance.stop())
        val content = a.window?.decorView as? FrameLayout ?: return
        val d = a.resources.displayMetrics.density
        val t = SmTexts.current
        val isSmall = small ?: banner.startSmall
        val text = TextView(a).apply {
            setTextColor(Color.WHITE)
            textSize = if (isSmall) 12f else 13f
            text = if (isSmall) "● " + t.bannerShort else if (control) t.bannerControl else t.bannerWatching
            maxLines = 2
            contentDescription = if (control) t.bannerControl else t.bannerWatching
            // Tapping the words switches between the full banner and a small pill
            if (banner.canShrink) setOnClickListener { small = !isSmall; showBanner(a) }
        }
        val stop = Button(a).apply {
            this.text = t.stop
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = null
            minWidth = 0
            minimumWidth = 0
            setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
            setOnClickListener { onStop?.run() }
        }
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = if (t.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPaddingRelative((16 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
            background = GradientDrawable().apply { setColor(banner.color); cornerRadius = 24 * d }
            elevation = 8 * d
            alpha = if (isSmall) 0.92f else 1f
            addView(text, if (isSmall) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stop)
        }
        val top = banner.position == SmBannerOptions.Position.TOP
        val vertical = if (top) Gravity.TOP else Gravity.BOTTOM
        val width = if (isSmall) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        val lp = FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, vertical or Gravity.CENTER_HORIZONTAL).apply {
            val m = (8 * d).toInt()
            if (top) setMargins(m, m + statusBar(a), m, m) else setMargins(m, m, m, m + navBar(a) + (banner.bottomOffsetDp * d).toInt())
        }
        content.addView(bar, lp)
        bar.translationY = dragY
        bar.translationX = if (isSmall) dragX else 0f
        if (banner.draggable) {
            // Drag it anywhere on the screen; a short tap still reaches the words and Stop
            val slop = 8 * d
            var downX = 0f
            var downY = 0f
            var startX = 0f
            var startY = 0f
            var moving = false
            val drag = View.OnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = bar.translationX; startY = bar.translationY; moving = false; false }
                    MotionEvent.ACTION_MOVE -> {
                        if (!moving && (Math.abs(e.rawY - downY) > slop || Math.abs(e.rawX - downX) > slop)) moving = true
                        if (moving) {
                            val h = content.height.toFloat()
                            bar.translationY = (startY + e.rawY - downY).coerceIn(-h + bar.height * 2, h - bar.height * 2).let { if (top) it.coerceAtLeast(0f) else it.coerceAtMost(0f) }
                            if (isSmall) bar.translationX = (startX + e.rawX - downX).coerceIn(-content.width / 2f + bar.width / 2f, content.width / 2f - bar.width / 2f)
                            dragY = bar.translationY
                            dragX = bar.translationX
                        }
                        moving
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (moving) { v.cancelLongPress(); v.isPressed = false }; moving }
                    else -> false
                }
            }
            bar.setOnTouchListener(drag)
            text.setOnTouchListener(drag)
        }
        banner_ = bar
        bannerText = text
    }

    private fun statusBar(a: Activity): Int {
        val insets = a.window?.decorView?.rootWindowInsets ?: return 0
        @Suppress("DEPRECATION")
        return insets.systemWindowInsetTop
    }

    private fun navBar(a: Activity): Int {
        val insets = a.window?.decorView?.rootWindowInsets ?: return 0
        @Suppress("DEPRECATION")
        return insets.systemWindowInsetBottom
    }

    private fun removeBanner() {
        banner_?.let { (it.parent as? ViewGroup)?.removeView(it) }
        banner_ = null
        bannerText = null
    }

    /** For tests: the banner's text, or null when hidden. */
    internal fun bannerShown(): String? = bannerText?.text?.toString()
}
