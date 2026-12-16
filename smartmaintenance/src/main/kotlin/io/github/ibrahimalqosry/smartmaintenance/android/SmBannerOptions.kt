package io.github.ibrahimalqosry.smartmaintenance.android

import android.graphics.Color

/** The screen-sharing banner: `SmScreenAndroid.banner`. Changes show at once, even while it is on screen. */
class SmBannerOptions {
    enum class Position { TOP, BOTTOM }

    /** Top or bottom of the screen. Bottom by default; top keeps it off bottom navigation and buttons. */
    var position: Position = Position.BOTTOM
        set(v) { field = v; onChange() }

    /** Extra space above the bottom edge in dp, e.g. the height of your bottom navigation bar. */
    var bottomOffsetDp: Int = 0
        set(v) { field = v; onChange() }

    /** Start as a small pill ("● Support  Stop") instead of the full sentence. */
    var startSmall: Boolean = false
        set(v) { field = v; onChange() }

    /** The user may tap the words to switch between the full banner and the small pill. */
    var canShrink: Boolean = true
        set(v) { field = v; onChange() }

    /** The user may drag it up and down (and sideways when small). Kept until the session ends. */
    var draggable: Boolean = true
        set(v) { field = v; onChange() }

    /** The banner's colour (red by default, so it's noticed). */
    var color: Int = Color.parseColor("#B3261E")
        set(v) { field = v; onChange() }

    /**
     * False: the SDK shows no banner and your app shows its own notice, using `SmartMaintenance.addScreenListener`.
     * It must say support can see (and control) the app and have a Stop that calls `SmartMaintenance.instance?.stop()`.
     */
    var visible: Boolean = true
        set(v) { field = v; onChange() }

    internal var onChange: () -> Unit = {}
}
