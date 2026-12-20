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
import android.os.Build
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
import java.util.concurrent.Executor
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
    private var showing = false  // a session runs: the bar is up
    private var sharing = false  // the screen is shared too
    private var control = false
    private var onStopSharing: Runnable? = null
    private var onEnd: Runnable? = null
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
            // Dialogs, menus and bottom sheets are windows of their own: drawn on top where they really are
            for (w in onMain { windowsOver(activity) } ?: emptyList()) drawWindow(this, w, black)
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

    /** One of the app's windows over the activity (a dialog, a menu, a bottom sheet): where it sits in the activity's window. */
    private class Win(val view: View, val params: WindowManager.LayoutParams?, val x: Int, val y: Int)

    /** The app's other windows over [a], bottom to top. Read from WindowManagerGlobal; none if this Android hides it. */
    private fun windowsOver(a: Activity): List<Win> {
        val root = a.window?.decorView ?: return emptyList()
        val views: List<View>
        val params: List<WindowManager.LayoutParams?>
        try {
            val c = Class.forName("android.view.WindowManagerGlobal")
            val g = c.getMethod("getInstance").invoke(null)
            @Suppress("UNCHECKED_CAST")
            views = ArrayList(c.getDeclaredField("mViews").apply { isAccessible = true }.get(g) as List<View>)
            @Suppress("UNCHECKED_CAST")
            params = ArrayList(c.getDeclaredField("mParams").apply { isAccessible = true }.get(g) as List<WindowManager.LayoutParams?>)
        } catch (_: Throwable) { return emptyList() }
        val app = a.window?.attributes?.token
        val mine = setOfNotNull(app, root.windowToken, root.applicationWindowToken)
        val base = IntArray(2).also { root.getLocationOnScreen(it) }
        val out = ArrayList<Win>()
        for (i in views.indices) {
            val v = views[i]
            if (v === root || !v.isShown || v.width == 0 || v.height == 0) continue
            val p = params.getOrNull(i)
            // Only this activity's own windows (its dialogs and popups), never another screen's
            if (p?.token == null || p.token !in mine) continue
            val at = IntArray(2).also { v.getLocationOnScreen(it) }
            out.add(Win(v, p, at[0] - base[0], at[1] - base[1]))
        }
        return out
    }

    /** Draws one window into the picture: the dim behind a dialog, then the window, then its password fields in black. */
    private fun drawWindow(c: Canvas, w: Win, black: Paint) {
        val p = w.params
        if (p != null && p.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
            c.drawColor(Color.argb((p.dimAmount.coerceIn(0f, 1f) * 255).toInt(), 0, 0, 0))
        }
        val box = Rect(w.x, w.y, w.x + w.view.width, w.y + w.view.height)
        // A window the app marked secure is black in the picture
        if (p != null && p.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) { c.drawRect(box, black); return }
        val drawn = onMain {
            c.save(); c.translate(w.x.toFloat(), w.y.toFloat())
            try { w.view.draw(c); true } catch (_: Exception) { false } finally { c.restore() }
        } ?: false
        if (!drawn && Build.VERSION.SDK_INT >= 34) copyWindow(w.view)?.let { b ->
            // Hardware bitmaps can't be drawn by hand: copy what the window really shows, centred on it
            c.drawBitmap(b, w.x - (b.width - w.view.width) / 2f, w.y - (b.height - w.view.height) / 2f, null)
            b.recycle()
        }
        val masks = onMain { masksOf(w.view) } ?: emptyList()
        for (m in masks) c.drawRect(Rect(m.left + w.x, m.top + w.y, m.right + w.x, m.bottom + w.y), black)
    }

    @android.annotation.TargetApi(34)
    private fun copyWindow(v: View): Bitmap? {
        val got = CountDownLatch(1)
        var out: Bitmap? = null
        try {
            val req = PixelCopy.Request.Builder.ofWindow(v).build()
            PixelCopy.request(req, Executor { copier.post(it) }) { r -> if (r.status == PixelCopy.SUCCESS) out = r.bitmap; got.countDown() }
        } catch (_: Exception) { return null }
        return if (got.await(2, TimeUnit.SECONDS)) out else null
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
                        else -> KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())?.forEach { key(a, it) }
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
                        key(a, KeyEvent(KeyEvent.ACTION_DOWN, code))
                        key(a, KeyEvent(KeyEvent.ACTION_UP, code))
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
        // On screen minus where the activity's window is: right for a field in a dialog too
        val at = IntArray(2).also { f.getLocationOnScreen(it) }
        val base = IntArray(2).also { a.window?.decorView?.getLocationOnScreen(it) }
        at[0] -= base[0]; at[1] -= base[1]
        val pad = 4 * f.resources.displayMetrics.density
        return RectF(at[0] - pad, at[1] - pad, at[0] + f.width + pad, at[1] + f.height + pad)
    }

    /** The view with the focus: the window's own answer can be null while its view tree knows (seen in tests). */
    private fun focused(a: Activity): View? = keyWindow(a)?.findFocus() ?: a.currentFocus ?: a.window?.decorView?.findFocus()

    /** The top window over the activity that takes keys and typing (an open dialog), or null for the activity itself. */
    private fun keyWindow(a: Activity): View? = windowsOver(a).lastOrNull {
        val f = it.params?.flags ?: 0
        f and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
    }?.view

    private fun key(a: Activity, e: KeyEvent) { keyWindow(a)?.dispatchKeyEvent(e) ?: a.dispatchKeyEvent(e) }

    private fun point(input: Map<String, Any?>): Pair<Float, Float>? {
        val x = (input["x"] as? Number)?.toFloat() ?: return null
        val y = (input["y"] as? Number)?.toFloat() ?: return null
        return onMain {
            val root = top?.get()?.window?.decorView ?: return@onMain null
            if (root.width == 0) null else x * root.width to y * root.height
        }
    }

    private var stroke: Win? = null // the window a finger went down on, until it lifts (null: the activity)

    private fun touch(downTime: Long, action: Int, p: Pair<Float, Float>) {
        onMain {
            val a = top?.get() ?: return@onMain null
            if (action == MotionEvent.ACTION_DOWN) stroke = hit(a, p.first, p.second)
            val w = stroke?.takeIf { it.view.isAttachedToWindow }
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, p.first - (w?.x ?: 0), p.second - (w?.y ?: 0), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            if (w != null) w.view.dispatchTouchEvent(e) else a.dispatchTouchEvent(e)
            e.recycle()
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) stroke = null
        }
    }

    /** The window a touch at (x, y) goes to: the top one under it, or an open dialog (it takes touches outside too, to
     *  close when tapped outside); a popup that only watches outside touches is told, and the touch goes below. */
    private fun hit(a: Activity, x: Float, y: Float): Win? {
        for (w in windowsOver(a).asReversed()) {
            val f = w.params?.flags ?: 0
            if (f and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0) continue
            val inside = x >= w.x && y >= w.y && x < w.x + w.view.width && y < w.y + w.view.height
            if (inside || f and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL == 0) return w
            if (f and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH != 0) {
                val out = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_OUTSIDE, 0f, 0f, 0)
                w.view.dispatchTouchEvent(out); out.recycle()
            }
        }
        return null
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

    /** Older callers: a session that is being watched, with one Stop. */
    override fun status(watching: Boolean, control: Boolean, onStop: Runnable) = session(watching, watching, control, onStop, onStop)

    override fun session(session: Boolean, sharing: Boolean, control: Boolean, onStopSharing: Runnable, onEnd: Runnable) {
        main.post {
            this.onStopSharing = onStopSharing
            this.onEnd = onEnd
            val changed = session != showing || sharing != this.sharing || control != this.control
            showing = session
            this.sharing = sharing
            this.control = control
            if (!session) { removeBanner(); small = null; dragX = 0f; dragY = 0f }
            else if (changed || banner_ == null) top?.get()?.let { showBanner(it) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBanner(a: Activity) {
        removeBanner()
        if (!banner.visible) return // the app shows its own notice (Stop sharing: stopSharing(); End session: stop())
        val content = a.window?.decorView as? FrameLayout ?: return
        val d = a.resources.displayMetrics.density
        val t = SmTexts.current
        val isSmall = small ?: banner.startSmall
        val text = TextView(a).apply {
            setTextColor(Color.WHITE)
            textSize = if (isSmall) 12f else 13f
            // Sharing: what support can do. A session without sharing: that one is running.
            val words = if (!sharing) t.bannerSession else if (control) t.bannerControl else t.bannerWatching
            text = if (isSmall) "● " + t.bannerShort else words
            maxLines = 2
            contentDescription = words
            // Tapping the words switches between the full banner and a small pill
            if (banner.canShrink) setOnClickListener { small = !isSmall; showBanner(a) }
        }
        fun button(words: String, tap: () -> Unit) = Button(a).apply {
            this.text = words
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = null
            minWidth = 0
            minimumWidth = 0
            setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            setOnClickListener { tap() }
        }
        // Stop sharing ends only the sharing; End session ends the session. Two different actions.
        val buttons = buildList {
            if (sharing) add(button(t.stopSharing) { onStopSharing?.run() })
            if (!sharing || !isSmall) add(button(t.endSession) { onEnd?.run() })
        }
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = if (t.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPaddingRelative((16 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
            background = GradientDrawable().apply { setColor(if (sharing) banner.color else banner.sessionColor); cornerRadius = 24 * d }
            elevation = 8 * d
            alpha = if (isSmall) 0.92f else 1f
            addView(text, if (isSmall) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for (b in buttons) addView(b)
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

    /** For tests: how many of the app's windows are over [a]. */
    internal fun dialogCount(a: Activity): Int = windowsOver(a).size

    /** For tests: the banner's text, or null when hidden. */
    internal fun bannerShown(): String? = bannerText?.text?.toString()
}
