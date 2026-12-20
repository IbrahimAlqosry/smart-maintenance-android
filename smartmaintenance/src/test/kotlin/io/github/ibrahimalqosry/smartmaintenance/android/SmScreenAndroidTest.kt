package io.github.ibrahimalqosry.smartmaintenance.android

import android.app.Activity
import android.os.Looper
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmScreenAndroidTest {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun tapOn(host: SmScreenAndroid, root: android.view.View, v: android.view.View) {
        val at = IntArray(2).also { v.getLocationInWindow(it) }
        host.play(mapOf("t" to "tap", "x" to (at[0] + v.width / 2f) / root.width, "y" to (at[1] + v.height / 2f) / root.height))
    }

    @Test
    fun `support's taps, typing, Backspace and Back are played in the app, never into a password field`() {
        val host = SmScreenAndroid(RuntimeEnvironment.getApplication())
        val ctl = Robolectric.buildActivity(Activity::class.java).setup()
        val a = ctl.get()
        var clicks = 0
        val post = Button(a).apply { text = "Post"; setOnClickListener { clicks++ } }
        val name = EditText(a)
        val pin = EditText(a).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        a.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(post, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200))
            addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150))
            addView(pin, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150))
        })
        idle()
        val root = a.window.decorView
        tapOn(host, root, post)
        idle()
        assertEquals(1, clicks)

        tapOn(host, root, name)
        idle()
        if (!name.isFocused) name.requestFocus()
        idle()
        assertTrue("the name field has the focus", root.findFocus() === name)
        host.play(mapOf("t" to "text", "text" to "Mona"))
        idle()
        assertEquals("Mona", name.text.toString())
        host.play(mapOf("t" to "key", "key" to "backspace"))
        idle()
        assertEquals("Mon", name.text.toString())

        assertTrue(SmScreenAndroid.isPassword(pin))
        assertFalse(SmScreenAndroid.isPassword(name))
        tapOn(host, root, pin)
        idle()
        if (!pin.isFocused) pin.requestFocus()
        idle()
        host.play(mapOf("t" to "text", "text" to "1234"))
        idle()
        assertEquals("support never types into a password field", "", pin.text.toString())

        host.play(mapOf("t" to "key", "key" to "back"))
        idle()
        assertTrue(a.isFinishing)
    }

    @Test
    fun `support's drag reaches the app as a finger swipe, in any direction`() {
        val host = SmScreenAndroid(RuntimeEnvironment.getApplication())
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val seen = mutableListOf<Pair<Int, Float>>()
        val pad = android.view.View(a).apply {
            setOnTouchListener { _, e -> seen += e.actionMasked to e.rawX; true }
        }
        a.setContentView(pad, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        idle()
        host.play(mapOf("t" to "swipe", "x" to 0.8, "y" to 0.5, "x2" to 0.2, "y2" to 0.5, "ms" to 160))
        idle()
        assertEquals(android.view.MotionEvent.ACTION_DOWN, seen.first().first)
        assertEquals(android.view.MotionEvent.ACTION_UP, seen.last().first)
        assertTrue("moves along the way", seen.count { it.first == android.view.MotionEvent.ACTION_MOVE } >= 5)
        assertTrue("from right to left", seen.first().second > seen.last().second)
    }

    @Test
    fun `support's mouse is a live finger - down, the moves as they come, up`() {
        val host = SmScreenAndroid(RuntimeEnvironment.getApplication())
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val seen = mutableListOf<Pair<Int, Float>>()
        val pad = android.view.View(a).apply { setOnTouchListener { _, e -> seen += e.actionMasked to e.rawY; true } }
        a.setContentView(pad, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        idle()
        assertTrue(host.liveTouch)
        host.play(mapOf("t" to "touch", "p" to "down", "x" to 0.5, "y" to 0.2))
        for (i in 1..4) host.play(mapOf("t" to "touch", "p" to "move", "x" to 0.5, "y" to 0.2 + i * 0.1, "d" to 5))
        host.play(mapOf("t" to "touch", "p" to "up", "x" to 0.5, "y" to 0.6))
        idle()
        assertEquals(listOf(0, 2, 2, 2, 2, 1), seen.map { it.first }) // DOWN, MOVE x4, UP: one unbroken stroke
        assertTrue("it went down the screen", seen.last().second > seen.first().second)
    }

    @Test
    fun `the bar shows a running session, then sharing with Stop sharing and End session`() {
        val host = SmScreenAndroid(RuntimeEnvironment.getApplication())
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        var stoppedSharing = false
        var ended = false
        fun button(text: String): android.widget.Button? {
            fun find(v: android.view.View): android.widget.Button? = when {
                v is android.widget.Button && v.text.toString() == text -> v
                v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
                else -> null
            }
            return find(a.window.decorView)
        }
        host.session(true, false, false, Runnable { stoppedSharing = true }, Runnable { ended = true })
        idle()
        assertEquals("A support session is running", host.bannerShown())
        assertNull("nothing is shared", button("Stop sharing"))
        host.session(true, true, true, Runnable { stoppedSharing = true }, Runnable { ended = true })
        idle()
        assertEquals("Support can see and control this app", host.bannerShown())
        button("Stop sharing")!!.performClick()
        assertTrue(stoppedSharing)
        assertFalse("stopping the sharing doesn't end the session", ended)
        button("End session")!!.performClick()
        assertTrue(ended)
        host.session(false, false, false, Runnable {}, Runnable {})
        idle()
        assertNull(host.bannerShown())
    }

    @Test
    fun `an app dialog is in the picture and gets support's taps`() {
        val host = SmScreenAndroid(RuntimeEnvironment.getApplication())
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.setContentView(android.view.View(a).apply { setBackgroundColor(android.graphics.Color.WHITE) })
        var tapped = false
        val box = android.view.View(a).apply {
            setBackgroundColor(android.graphics.Color.GREEN)
            setOnClickListener { tapped = true }
        }
        val d = android.app.Dialog(a)
        d.setContentView(box, ViewGroup.LayoutParams(300, 300))
        d.show()
        idle()
        assertTrue("the dialog is a window of its own", host.dialogCount(a) >= 1)
        val p = IntArray(2).also { box.getLocationOnScreen(it) }
        val root = a.window.decorView
        val r = IntArray(2).also { root.getLocationOnScreen(it) }
        host.play(mapOf("t" to "tap", "x" to (p[0] - r[0] + 150.0) / root.width, "y" to (p[1] - r[1] + 150.0) / root.height))
        idle()
        assertTrue("the tap reached the dialog, not the screen under it", tapped)
    }

    @Test
    fun `the banner speaks the app's language, moves to the top and shrinks`() {
        val host = SmScreenAndroid(RuntimeEnvironment.getApplication())
        Robolectric.buildActivity(Activity::class.java).setup()
        try {
            io.github.ibrahimalqosry.smartmaintenance.SmTexts.use("ar")
            host.status(true, true) {}
            idle()
            assertEquals("الدعم يرى هذا التطبيق ويتحكم فيه", host.bannerShown())
            SmScreenAndroid.banner.position = SmBannerOptions.Position.TOP
            SmScreenAndroid.banner.startSmall = true
            idle()
            assertEquals("● الدعم", host.bannerShown())
            SmScreenAndroid.banner.visible = false
            idle()
            assertNull("the app shows its own notice", host.bannerShown())
        } finally {
            io.github.ibrahimalqosry.smartmaintenance.SmTexts.use("en")
            SmScreenAndroid.banner.visible = true
            SmScreenAndroid.banner.startSmall = false
            SmScreenAndroid.banner.position = SmBannerOptions.Position.BOTTOM
            host.status(false, false) {}
            idle()
        }
    }
}
