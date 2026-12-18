package dev.poc.nsogc

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView

/** The screen: a live controller picture per player, two settings buttons, and the debug log behind "Logs". */
class MainActivity : Activity(), ControllerService.Ui {
    private lateinit var controllers: List<ControllerView>
    private lateinit var labels: List<TextView>
    private var states: List<String?> = List(ControllerService.MAX_PADS) { null }
    private lateinit var stateView: TextView
    private lateinit var logView: TextView
    private lateinit var mainPage: View
    private lateinit var logPage: View
    private lateinit var logsButton: Button
    private lateinit var swapButton: Button
    private lateinit var panels: List<View>
    private lateinit var helper: TextView
    private val service get() = ControllerService.instance

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        ControllerService.clickOnly = prefs.getBoolean("clickOnly", false)

        logsButton = Button(this).apply { text = "Logs"; isAllCaps = false; setOnClickListener { showLogs(logPage.visibility != View.VISIBLE) } }
        // Quit: stops the service (gamepad, connection and notification go with it) and closes the app
        val quit = Button(this).apply {
            text = "Quit"; isAllCaps = false
            setOnClickListener { stopService(Intent(this@MainActivity, ControllerService::class.java)); finishAndRemoveTask() }
        }
        // [Logs] ... [Quit], at the two edges
        val topBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(logsButton)
            addView(View(context), LayoutParams(0, 0, 1f))
            addView(quit)
        }

        // Main page: one controller picture per player slot, side by side in landscape; tapping an empty one
        // searches for another controller
        controllers = List(ControllerService.MAX_PADS) { slot ->
            ControllerView(this).apply {
                setOnClickListener { if (states[slot] == null && service?.scanning != true) service?.start() ?: startService() }
                setOnLongClickListener {
                    if (states[slot] != "connected") return@setOnLongClickListener false
                    AlertDialog.Builder(this@MainActivity)
                        .setMessage("Disconnect controller ${slot + 1}?")
                        .setPositiveButton("Disconnect") { _, _ -> service?.disconnect(slot) }
                        .setNegativeButton("Cancel", null)
                        .show()
                    true
                }
            }
        }
        labels = List(ControllerService.MAX_PADS) {
            TextView(this).apply { gravity = Gravity.CENTER; textSize = 16f; setTextColor(0xFFB8B4D0.toInt()); setPadding(0, 16, 0, 16) }
        }
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        panels = controllers.indices.map { slot ->
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(controllers[slot], LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
                addView(labels[slot])
            }
        }
        mainPage = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            for (p in panels) addView(p, if (landscape) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f) else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }

        // Logs page: debug readout and log, plus the low-level tools
        stateView = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 13f }
        logView = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        val scan = Button(this).apply { text = "Scan & connect"; setOnClickListener { service?.start() ?: startService() } }
        val rumbleDirect = Button(this).apply { // BLE command only, bypassing Android
            text = "Rumble (direct BLE)"
            setOnClickListener { service?.rumbleAll(true); postDelayed({ service?.rumbleAll(false) }, 500) }
        }
        // Through Android's vibrator API, the path games use (the connect buzz and the button above are direct BLE)
        val rumbleAndroid = Button(this).apply { text = "Rumble (via Android)"; setOnClickListener { service?.androidRumble() } }
        logPage = ScrollView(this).apply {
            visibility = View.GONE
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(context).apply { addView(scan); addView(rumbleDirect); addView(rumbleAndroid) })
                addView(stateView); addView(logView)
            })
        }
        val pages = FrameLayout(this).apply { addView(mainPage); addView(logPage) }

        // Bottom bar
        lateinit var mode: Button
        fun modeLabel() { mode.text = if (ControllerService.clickOnly) "L2/R2: Digital" else "L2/R2: Analog" }
        mode = bottomButton {
            ControllerService.clickOnly = !ControllerService.clickOnly
            prefs.edit().putBoolean("clickOnly", ControllerService.clickOnly).apply()
            service?.log("trigger mode: ${if (ControllerService.clickOnly) "click only" else "analog"}")
            modeLabel()
        }
        modeLabel()
        // Swap order: players 1 and 2 trade places (LEDs, input, rumble) without reconnecting; needs a player 2
        swapButton = bottomButton(::swapPlayers).apply { text = "Swap order" }
        // Shown only while a controller is connected; INVISIBLE (not GONE) keeps its line reserved so nothing moves
        helper = TextView(this).apply {
            text = "Long press a controller to disconnect it"; gravity = Gravity.CENTER; textSize = 14f
            setTextColor(0xFF8F8AAE.toInt()); setPadding(0, 16, 0, 0); visibility = View.INVISIBLE
        }
        val bottomBar = LinearLayout(this).apply {
            addView(mode, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 12 })
            addView(swapButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 12 })
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF15131F.toInt())
            setPadding(32, 24, 32, 32)
            addView(topBar)
            addView(pages, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bottomBar)
            addView(helper)
        })
        val wanted = ControllerService.PERMS +
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        requestPermissions(wanted, 1)
    }

    private fun bottomButton(onClick: () -> Unit) = Button(this).apply {
        isAllCaps = false; textSize = 16f; setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(0xFF4E3F9A.toInt())
        setOnClickListener { onClick() }
    }

    // The swap happens at once (input moves immediately); then each picture starts where the other one was and
    // slides home, so they appear to trade places. Only the panels' translation animates: no redraws.
    private fun swapPlayers() {
        service?.swap() ?: return
        val (a, b) = panels
        val dx = (b.left - a.left).toFloat(); val dy = (b.top - a.top).toFloat()
        for ((p, from) in listOf(a to 1f, b to -1f)) {
            p.animate().cancel()
            p.translationX = dx * from; p.translationY = dy * from
            p.animate().translationX(0f).translationY(0f).setDuration(300).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun showLogs(show: Boolean) {
        logPage.visibility = if (show) View.VISIBLE else View.GONE
        mainPage.visibility = if (show) View.GONE else View.VISIBLE
        logsButton.text = if (show) "Close" else "Logs"
    }

    @Deprecated("Back closes the logs first")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (logPage.visibility == View.VISIBLE) showLogs(false) else super.onBackPressed() }

    // Opening the app (or coming back to it) starts the service, which scans unless it is connected.
    // Also runs right after the permission dialog closes.
    override fun onResume() {
        super.onResume()
        ControllerService.ui = this
        stateView.text = service?.lastReadout ?: "Press SYNC on the controller. Scanning starts when the app opens."
        logView.text = service?.logText ?: ""
        onPlayers(service?.playerStates() ?: List(ControllerService.MAX_PADS) { null })
        startService()
    }

    override fun onPause() {
        ControllerService.ui = null // no updates while the screen isn't visible
        super.onPause()
    }

    private fun startService() {
        if (ControllerService.PERMS.all { checkSelfPermission(it) == PERMISSION_GRANTED })
            startForegroundService(Intent(this, ControllerService::class.java).setAction(ControllerService.ACTION_AUTO))
    }

    override fun onLog(line: String) { logView.append(line + "\n") }
    override fun onReadout(text: String) { stateView.text = text }
    override fun onInput(slot: Int, buttons: List<String>, values: FloatArray) {
        if (controllers[slot].connected) controllers[slot].show(buttons, values)
    }
    override fun onStatus(text: String) = refresh()
    override fun onPlayers(states: List<String?>) { this.states = states; refresh() }

    private fun refresh() {
        swapButton.isEnabled = states.getOrNull(1) == "connected"
        swapButton.alpha = if (swapButton.isEnabled) 1f else 0.4f
        helper.visibility = if ("connected" in states) View.VISIBLE else View.INVISIBLE
        val firstFree = states.indexOfFirst { it == null }
        states.forEachIndexed { slot, state ->
            controllers[slot].connected = state == "connected"
            labels[slot].text = "Player ${slot + 1} · " + when {
                state == "connected" -> "Connected"
                state == "connecting" -> "Connecting…"
                slot == firstFree && service?.scanning == true -> "Searching… press SYNC on the controller"
                slot == firstFree && service?.statusText == "Bluetooth is off" -> "Bluetooth is off — tap to retry"
                else -> "Tap to connect"
            }
        }
    }

    // Android's view of the virtual gamepad goes to the readout; our pad's buttons don't act on this screen.
    override fun dispatchKeyEvent(e: KeyEvent) = service?.onAndroidKey(e) == true || super.dispatchKeyEvent(e)
    override fun dispatchGenericMotionEvent(e: MotionEvent) = service?.onAndroidMotion(e) == true || super.dispatchGenericMotionEvent(e)
}
