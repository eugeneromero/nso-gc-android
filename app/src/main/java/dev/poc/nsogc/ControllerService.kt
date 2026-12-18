package dev.poc.nsogc

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattCharacteristic.PROPERTY_INDICATE
import android.bluetooth.BluetoothGattCharacteristic.PROPERTY_NOTIFY
import android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE
import android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Handler
import android.os.IBinder
import android.os.Parcel
import android.os.Looper
import android.os.VibrationEffect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

// Owns the controller connections and their virtual gamepads, as a foreground service so it keeps running
// while games are in front. Each controller is a Pad in a player slot, with its own GATT connection,
// command queue, calibration and rumble; virtual gamepads belong to the slots. The BLE sequence per controller mirrors the PC
// app's Bleak path (bleak_backend.py): connect, MTU, discover, handshake write, subscribe to every notify
// characteristic, send init commands. MainActivity only shows what this service produces.
@SuppressLint("MissingPermission") // start() checks both permissions before any BLE call
@Suppress("DEPRECATION") // pre-API-33 GATT calls keep the app working on Android 12
class ControllerService : Service() {
    /** What the screen shows; set by MainActivity while it is open. */
    interface Ui {
        fun onLog(line: String); fun onReadout(text: String); fun onStatus(text: String)
        fun onPlayers(states: List<String?>) // per slot: null (empty), "connecting" or "connected"
        fun onInput(slot: Int, buttons: List<String>, values: FloatArray)
    }

    companion object {
        var instance: ControllerService? = null
            private set
        var ui: Ui? = null
        var clickOnly = false // trigger mode: analog axis, or L2/R2 (and a full axis) only at the end click
        val PERMS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        const val MAX_PADS = 2 // Sw2.led has patterns for up to 4
        const val ACTION_AUTO = "dev.poc.nsogc.AUTO" // app opened: scan if nothing is connected or scanning
        const val ACTION_CONNECT = "dev.poc.nsogc.CONNECT" // scan for one more controller
        const val ACTION_CANCEL = "dev.poc.nsogc.CANCEL" // stop searching; connected controllers stay
        const val ACTION_DISCONNECT = "dev.poc.nsogc.DISCONNECT"
        private const val CHANNEL = "status"
        private const val NOTIFICATION_ID = 1
    }

    val logText = StringBuilder() // whole log, so a reopened screen shows the history
    var lastReadout = "Press SYNC on the controller. Scanning starts when the app opens."
        private set
    private val perms = PERMS
    private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val main = Handler(Looper.getMainLooper())
    private val adapter by lazy { getSystemService(BluetoothManager::class.java).adapter }
    private val pads = arrayOfNulls<Pad>(MAX_PADS)
    // Virtual gamepads belong to player slots, not controllers: a swap changes which controller feeds each one,
    // so games see no device come or go. A slot's gamepad is created on its first report and closed when it empties.
    private val gamepads = arrayOfNulls<UinputGamepad>(MAX_PADS)
    private val gamepadStates = Array(MAX_PADS) { "off" } // off -> active | unavailable
    var scanning = false
        private set
    private var bluetoothOff = false
    private val scanTimeout = Runnable { if (scanning) { stopScan(); log("No controller found in 30 s"); update() } }
    private val seenDevices = mutableSetOf<String>()
    private var vibInfo = "Android vibrators: not checked yet"
    // Debug readout, Android side: what Android delivers from our virtual gamepads
    private var androidDevice = -1 // device id of the last NSO event
    private val androidAxes = mutableMapOf<Int, Float>()
    private val events = ArrayDeque<String>() // controller L/R clicks and Android key events, newest first
    private val clicks = IntArray(4) // controller L clicks, Android L2 downs, controller R clicks, Android R2 downs
    private val repeats = IntArray(2) // Android L2/R2 downs marked as repeats (a second down while already down)

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Controller status", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        log("NSO GameCube Controller v${packageManager.getPackageInfo(packageName, 0).versionName}")
        excludeFromThorMapping()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification()) // answers every startForegroundService()
        when (intent?.action) {
            ACTION_DISCONNECT -> disconnect()
            ACTION_CANCEL -> { if (scanning) log("Search cancelled"); stopScan(); update() }
            ACTION_CONNECT -> start()
            ACTION_AUTO -> if (pads.all { it == null } && !scanning) start()
        }
        return START_NOT_STICKY // after a crash or kill, the user reopens the app (SYNC is needed anyway)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun playerStates(): List<String?> = pads.map { it?.state }

    var statusText = "Disconnected"
        private set

    // The notification stays while the app runs; its actions follow the connections (Quit in the app ends it)
    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun action(label: String, action: String, code: Int) = Notification.Action.Builder(null, label,
            PendingIntent.getForegroundService(this, code, Intent(this, ControllerService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("NSO GameCube Controller")
            .setContentText(statusText)
            .setContentIntent(open)
            .apply {
                if (scanning) addAction(action("Cancel", ACTION_CANCEL, 1))
                else if (pads.any { it == null }) addAction(action(if (pads.all { it == null }) "Connect" else "Connect another", ACTION_CONNECT, 2))
                if (pads.any { it != null }) addAction(action("Disconnect", ACTION_DISCONNECT, 3))
            }
            .setOngoing(true)
            .build()
    }

    /** Recomputes the status line and pushes it to the notification and the screen. */
    private fun update() {
        val connected = pads.count { it?.state == "connected" }
        statusText = when {
            scanning -> "Scanning — press SYNC"
            bluetoothOff && pads.all { it == null } -> "Bluetooth is off"
            pads.any { it?.state == "connecting" } -> "Connecting…"
            connected == 0 -> "Disconnected"
            else -> "$connected controller${if (connected == 1) "" else "s"} connected"
        }
        ui?.onStatus(statusText)
        ui?.onPlayers(playerStates())
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    // AYN's mapping service (com.odin.mapping) grabs every gamepad and replaces it with a copy that has the
    // built-in pad's IDs and no rumble, unless the device name is on its blacklist. Its exported SDK API
    // (com.ro.mapping.sdk.IServerApi) reads the persisted list (transaction 35) and adds or removes one entry
    // (36: int 1 = add / else remove, name). Add appends without checking, so we add only when missing and
    // drop extra copies left by v0.12, which added on every start. All our virtual gamepads share the name.
    private fun excludeFromThorMapping() {
        val name = UinputGamepad.NAME
        val conn = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName, b: IBinder) {
                fun call(code: Int, args: (Parcel) -> Unit = {}): Parcel {
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeInterfaceToken("com.ro.mapping.sdk.IServerApi")
                        args(data)
                        b.transact(code, data, reply, 0)
                        reply.readException()
                    } finally { data.recycle() }
                    return reply
                }
                fun edit(add: Boolean) = call(36) { it.writeInt(if (add) 1 else 0); it.writeString(name) }.recycle()
                try {
                    val count = call(35).let { r -> (r.createStringArrayList() ?: emptyList<String>()).count { it == name }.also { r.recycle() } }
                    if (count == 0) edit(add = true)
                    repeat(count - 1) { edit(add = false) }
                    log("Thor mapping service: \"$name\" excluded (was listed $count time${if (count == 1) "" else "s"})")
                } catch (e: Exception) {
                    log("Thor mapping service: exclude failed (${e.message})")
                } finally {
                    unbindService(this)
                }
            }
            override fun onServiceDisconnected(n: ComponentName) {}
        }
        val intent = Intent("com.ro.mapping.action.MAPPING_SERVICE").setPackage("com.odin.mapping")
        if (!bindService(intent, conn, Context.BIND_AUTO_CREATE)) {
            try { unbindService(conn) } catch (_: Exception) {}
            log("Thor mapping service not found")
        }
    }

    // Shows what Android itself makes of the virtual gamepads (fed by MainActivity's key/motion dispatch).
    // Returns true when the event is ours, so its buttons don't act on the app's own screen.
    fun onAndroidKey(e: KeyEvent): Boolean {
        val ours = e.device?.name?.startsWith("NSO GameCube") == true
        val trigger = when (e.keyCode) { KeyEvent.KEYCODE_BUTTON_L2 -> 0; KeyEvent.KEYCODE_BUTTON_R2 -> 1; else -> -1 }
        if (!ours && trigger < 0) return false
        val down = e.action == KeyEvent.ACTION_DOWN
        if (down && trigger >= 0) { if (e.repeatCount == 0) clicks[trigger * 2 + 1]++ else if (e.repeatCount == 1) repeats[trigger]++ }
        if (e.repeatCount == 0 || (trigger >= 0 && e.repeatCount == 1)) {
            val repeat = if (e.repeatCount > 0) " REPEAT" else ""
            val from = if (ours) " id ${e.deviceId}" else ", from ${e.device?.name} id ${e.deviceId}"
            event("Android ${KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_")} ${if (down) "down" else "up"}$repeat (evdev ${e.scanCode}$from)", e.eventTime)
        }
        return ours
    }

    fun onAndroidMotion(e: MotionEvent): Boolean {
        if (e.device?.name?.startsWith("NSO GameCube") != true) return false
        androidDevice = e.deviceId
        e.device.motionRanges.forEach { androidAxes[it.axis] = e.getAxisValue(it.axis) }
        return true
    }

    override fun onDestroy() {
        unregisterReceiver(bondReceiver)
        if (perms.all { checkSelfPermission(it) == PERMISSION_GRANTED }) { stopScan(); pads.forEach { it?.close() } }
        gamepads.indices.forEach(::closeGamepad)
        instance = null
        super.onDestroy()
    }

    /** Scans for one more controller, which takes the lowest free player slot. */
    fun start() {
        if (!perms.all { checkSelfPermission(it) == PERMISSION_GRANTED }) { log("Nearby devices permission not granted"); return }
        if (adapter?.isEnabled != true) { log("Turn Bluetooth on first"); bluetoothOff = true; update(); return }
        bluetoothOff = false
        if (scanning) return
        if (pads.none { it == null }) { log("All $MAX_PADS player slots are taken"); return }
        scanning = true
        seenDevices.clear()
        log("Scanning… (press SYNC on the controller)")
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        adapter.bluetoothLeScanner.startScan(null, settings, scanCb)
        main.postDelayed(scanTimeout, 30_000)
        update()
    }

    /** Stops a search and drops every connection; the service and its notification stay. */
    fun disconnect() {
        stopScan()
        pads.forEach { it?.disconnect() }
        update()
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        main.removeCallbacks(scanTimeout)
        adapter?.bluetoothLeScanner?.stopScan(scanCb)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            if (!scanning) return
            val mfg = r.scanRecord?.manufacturerSpecificData
            val companyIds = (0 until (mfg?.size() ?: 0)).map { mfg!!.keyAt(it) }
            val desc = "${r.device.address} name=${r.scanRecord?.deviceName} rssi=${r.rssi} " +
                "mfg=${companyIds.joinToString { "0x%04X:%s".format(it, Sw2.hex(mfg!!.get(it))) }}"
            if (seenDevices.add(r.device.address)) log("  seen $desc") // shows what the controller advertises if no match
            if (!Sw2.isNintendo(r.device.address, companyIds) && r.scanRecord?.deviceName != "DeviceName") return
            if (pads.any { it?.device?.address == r.device.address }) return // already one of ours
            val slot = pads.indexOfFirst { it == null }
            stopScan()
            if (slot < 0) return
            log("Found $desc")
            pads[slot] = Pad(slot, r.device).also { it.connect() }
            update()
        }

        override fun onScanFailed(errorCode: Int) { scanning = false; log("Scan failed: error $errorCode"); update() }
    }

    private fun padGone(p: Pad) { if (pads[p.slot] === p) { pads[p.slot] = null; closeGamepad(p.slot); update() } }

    /** Drops one controller; the other stays. */
    fun disconnect(slot: Int) { pads[slot]?.disconnect(); update() }

    /** Swaps players 1 and 2 without reconnecting: new LEDs, and each controller now feeds the other slot's gamepad. */
    fun swap() {
        if (pads[1] == null) return
        pads.forEach { it?.rumble(false) } // a buzz meant for the old player shouldn't carry over
        val first = pads[0]
        pads[0] = pads[1]; pads[1] = first
        pads.forEachIndexed { slot, p -> p?.slot = slot; p?.sendLed() }
        pads.indices.filter { pads[it] == null }.forEach(::closeGamepad)
        log("Players swapped")
        update()
    }

    private fun gamepad(slot: Int): UinputGamepad? {
        if (gamepadStates[slot] == "off") {
            gamepads[slot] = try {
                // Android's vibrator requests for this slot's gamepad go to whichever controller is in the slot
                UinputGamepad(onRumble = { on -> ui { pads[slot]?.rumble(on) } },
                    onFf = { msg -> ui { pads[slot]?.ffRequests = (pads[slot]?.ffRequests ?: 0) + 1; event("P${slot + 1} $msg") } }).also {
                    log("P${slot + 1}: virtual gamepad created")
                    main.postDelayed(::logGamepads, 1000) // what Android registered, to spot remapping layers
                }
            } catch (e: Exception) {
                log("P${slot + 1}: can't create virtual gamepad (${e.message})")
                null
            }
            gamepadStates[slot] = if (gamepads[slot] != null) "active" else "unavailable"
        }
        return gamepads[slot]
    }

    private fun closeGamepad(slot: Int) {
        gamepads[slot]?.let { try { it.close() } catch (_: Exception) {} }
        gamepads[slot] = null
        gamepadStates[slot] = "off"
    }

    /** Debug readout for the Logs screen: each controller, then what Android receives. */
    private fun publishReadout() {
        fun a(axis: Int) = androidAxes[axis]?.let { "%5.2f".format(it) } ?: "  n/a"
        lastReadout = (pads.mapNotNull { it?.readout } + listOf(
            "Android (last motion from device id $androidDevice)",
            "  X ${a(MotionEvent.AXIS_X)}  Y ${a(MotionEvent.AXIS_Y)}  Z ${a(MotionEvent.AXIS_Z)}  RZ ${a(MotionEvent.AXIS_RZ)}",
            "  BRAKE ${a(MotionEvent.AXIS_BRAKE)}  GAS ${a(MotionEvent.AXIS_GAS)}  HATX ${a(MotionEvent.AXIS_HAT_X)}  HATY ${a(MotionEvent.AXIS_HAT_Y)}",
            "  $vibInfo",
            "  Clicks L ${clicks[0]} -> L2 ${clicks[1]} (+${repeats[0]} repeat)    R ${clicks[2]} -> R2 ${clicks[3]} (+${repeats[1]} repeat)",
            "Events (newest first, ms):",
        ) + events).joinToString("\n")
        ui?.onReadout(lastReadout)
    }

    private fun event(what: String, time: Long = SystemClock.uptimeMillis()) {
        events.addFirst("  ${time % 100_000}  $what")
        while (events.size > 8) events.removeLast()
    }

    /** One controller in one player slot. */
    private inner class Pad(var slot: Int, val device: BluetoothDevice) {
        var state = "connecting"
        var readout: String? = null
        var ffRequests = 0 // rumble requests from Android for the gamepad this controller feeds
        val ranges = List(4) { StickRange() } // LX LY RX RY stick calibration, follows the controller on a swap
        private val tag get() = "P${slot + 1}"
        private var gatt: BluetoothGatt? = null
        private val ops = ArrayDeque<() -> Unit>() // Android GATT allows one operation in flight per connection
        private val seenSources = mutableSetOf<String>()
        private var cmdChar: BluetoothGattCharacteristic? = null // SW2 command channel, also takes rumble
        private var quietWrites = false // after init, successful writes (rumble) aren't logged
        private var rumbleSent = false
        private var rumbleOn = 0 // rumble on commands sent
        private val stickCal = arrayOfNulls<IntArray>(2) // left, right: from Sw2.stickCalibration
        private val flashReads = ArrayDeque<Int>() // calibration blocks still to read, one at a time
        private var lastL = false
        private var lastR = false
        private var lastUi = 0L
        private var lastButtons = emptyList<String>()
        private var rateStart = 0L
        private var rateCount = 0
        private var hz = 0
        private var closed = false

        fun connect() {
            log("Connecting… (bond state ${bondName(device.bondState)})")
            gatt = device.connectGatt(this@ControllerService, false, callback, BluetoothDevice.TRANSPORT_LE)
        }

        fun log(msg: String) = this@ControllerService.log("$tag: $msg")

        /** Drops the connection; the callback (or the timer, for a cancelled connect) finishes the cleanup. */
        fun disconnect() {
            val g = gatt ?: return
            log("Disconnecting")
            g.disconnect()
            gatt = null // closed by the callback, or by this timer for a cancelled connect, which may not call back
            main.postDelayed({ g.close() }, 1000)
            close()
        }

        fun close() {
            if (closed) return
            closed = true
            gatt?.close(); gatt = null; ops.clear(); cmdChar = null; flashReads.clear()
            padGone(this)
        }

        // GATT callbacks arrive on a binder thread; everything is handed to the main thread.
        private val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = ui {
                if (closed) { g.close(); return@ui }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    log("Connected (status $status). Requesting MTU 512")
                    g.requestMtu(512)
                } else {
                    log("Disconnected (status $status)")
                    close()
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = ui {
                log("MTU $mtu (status $status)")
                if (mtu < 66) log("WARNING: MTU too small, 63-byte reports will be dropped")
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = ui {
                log("Services discovered (status $status)")
                val chars = g.services.flatMap { it.characteristics }.sortedBy { it.instanceId }
                chars.forEach { log("  ${name(it)} ${it.uuid} ${props(it)}") }
                val writable = chars.filter { it.properties and (PROPERTY_WRITE or PROPERTY_WRITE_NO_RESPONSE) != 0 }
                val notify = chars.filter { it.properties and (PROPERTY_NOTIFY or PROPERTY_INDICATE) != 0 }
                val handshake = writable.firstOrNull() ?: return@ui log("No writable characteristic, not the controller")
                // Command channel (0x0014): 2nd write-without-response char of the service that has >= 3 of them
                val cmd = g.services
                    .map { s -> s.characteristics.filter { it.properties and PROPERTY_WRITE_NO_RESPONSE != 0 }.sortedBy { it.instanceId } }
                    .firstOrNull { it.size >= 3 }?.get(1) ?: handshake
                log("Handshake char ${name(handshake)}, command char ${name(cmd)}")
                cmdChar = cmd
                write(handshake, Sw2.HANDSHAKE)
                notify.forEach(::subscribe)
                write(cmd, Sw2.DEFAULT_REPORT, noResponse = true)
                write(cmd, Sw2.led(slot), noResponse = true)
                write(handshake, Sw2.SET_INPUT_MODE)
                enqueue {
                    log("Init sent as player ${slot + 1}. Press buttons or move the sticks."); quietWrites = true
                    state = "connected"; update()
                    rumble(true); main.postDelayed({ rumble(false) }, 500) // half-second buzz shows which controller connected
                    next()
                }
                flashReads.addAll(listOf(Sw2.FACTORY_LEFT, Sw2.FACTORY_RIGHT, Sw2.USER_LEFT, Sw2.USER_RIGHT))
                readNextFlash()
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = ui {
                if (!quietWrites || status != 0) log("Write ${name(c)} status $status${authHint(status)}")
                next()
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = ui {
                log("Subscribe ${name(d.characteristic)} status $status${authHint(status)}"); next()
            }

            @Deprecated("Still the callback Android 12 calls")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                val v = c.value.copyOf() // the stack reuses this buffer, copy before switching threads
                ui { if (!closed) onReport(c, v) }
            }
        }

        private fun onReport(c: BluetoothGattCharacteristic, v: ByteArray) {
            if (seenSources.add("${name(c)}/${v.size}")) log("First notify from ${name(c)}, ${v.size} bytes: ${Sw2.hex(v)}")
            Sw2.flashData(v)?.let { onFlashBlock(it); return }
            val s = Sw2.decode(v) ?: return
            val l = "L" in s.buttons
            val r = "R" in s.buttons
            if (l != lastL) { if (l) clicks[0]++; event("$tag L click ${if (l) "down" else "up"} (analog ${s.lt})") }
            if (r != lastR) { if (r) clicks[2]++; event("$tag R click ${if (r) "down" else "up"} (analog ${s.rt})") }
            lastL = l; lastR = r
            gamepad(slot)?.let { pad ->
                try { pad.send(s, ranges, clickOnly) } catch (e: IOException) {
                    log("Virtual gamepad write failed: ${e.message}"); closeGamepad(slot); gamepadStates[slot] = "unavailable"
                }
            }
            val now = SystemClock.uptimeMillis()
            rateCount++
            if (now - rateStart >= 1000) { hz = rateCount; rateCount = 0; rateStart = now }
            // ~30 fps is plenty for the screen, none while it is closed; button changes go out at once so short taps show
            if (ui == null || (now - lastUi < 33 && s.buttons == lastButtons)) return
            lastUi = now
            lastButtons = s.buttons
            readout = readout(s)
            publishReadout()
            ui?.onInput(slot, s.buttons, sentValues())
        }

        /** What games receive: sticks -1..1 (Y down) and triggers 0..1, from the last virtual gamepad report. */
        private fun sentValues(): FloatArray {
            val b = ByteBuffer.wrap(gamepads[slot]?.lastReport ?: ByteArray(13)).order(ByteOrder.LITTLE_ENDIAN)
            return floatArrayOf(b.getShort(3) / 32767f, b.getShort(5) / 32767f, b.getShort(7) / 32767f, b.getShort(9) / 32767f,
                (b.get(11).toInt() and 0xFF) / 255f, (b.get(12).toInt() and 0xFF) / 255f)
        }

        private fun readout(s: Sw2.State): String {
            val sent = ByteBuffer.wrap(gamepads[slot]?.lastReport ?: ByteArray(13)).order(ByteOrder.LITTLE_ENDIAN)
            fun row(label: String, raw: Int, sentValue: Int) = "%-10s%6d%8d".format(label, raw, sentValue)
            val rg = ranges
            return listOf(
                "Player ${slot + 1}   ${device.address}   $hz Hz (#${s.counter})   Gamepad ${gamepadStates[slot]}",
                "Buttons   ${s.buttons.joinToString(" ").ifEmpty { "-" }}",
                "%-10s%6s%8s".format("", "raw", "sent"),
                row("Stick X", s.lx, sent.getShort(3).toInt()),
                row("Stick Y", s.ly, sent.getShort(5).toInt()),
                row("C-stick X", s.rx, sent.getShort(7).toInt()),
                row("C-stick Y", s.ry, sent.getShort(9).toInt()),
                row("Trigger L", s.lt, sent.get(11).toInt() and 0xFF),
                row("Trigger R", s.rt, sent.get(12).toInt() and 0xFF),
                "Range     " + listOf("LX", "LY", "RX", "RY").zip(rg).joinToString("  ") { (n, r) -> "$n ${r.center} -${r.neg}/+${r.pos}" } +
                    if (rg.all { it.calibrated }) "  (controller calibration)" else "  (learned)",
                "Rumble    ${if (rumbleSent) "ON " else "off"}  on-commands $rumbleOn  FF requests from Android $ffRequests",
                "",
            ).joinToString("\n")
        }

        private fun readNextFlash() { cmdChar?.let { c -> flashReads.firstOrNull()?.let { write(c, Sw2.flashRead(it), noResponse = true) } } }

        // Responses come in request order, so each one belongs to the first address still queued.
        // shortcut: no timeout; if a read goes unanswered the rest are skipped and the learned range stays.
        private fun onFlashBlock(block: ByteArray) {
            val address = flashReads.removeFirstOrNull() ?: return
            val side = if (address == Sw2.FACTORY_LEFT || address == Sw2.USER_LEFT) 0 else 1
            val user = address == Sw2.USER_LEFT || address == Sw2.USER_RIGHT
            val cal = Sw2.stickCalibration(address, block)
            log("Flash 0x%X: %s".format(address, cal?.let {
                "${if (user) "user" else "factory"} ${if (side == 0) "left" else "right"} stick center ${it[0]}/${it[1]} " +
                    "reach X +${it[2]}/-${it[4]} Y +${it[3]}/-${it[5]}"
            } ?: "no user calibration"))
            if (cal != null) { stickCal[side] = cal; applyCalibration() }
            readNextFlash()
        }

        private fun applyCalibration() {
            stickCal.forEachIndexed { side, c ->
                if (c == null) return@forEachIndexed
                val ok = ranges[side * 2].calibrate(c[0], c[2], c[4]) and ranges[side * 2 + 1].calibrate(c[1], c[3], c[5])
                if (!ok) log("Calibration for ${if (side == 0) "left" else "right"} stick looks wrong, keeping the learned range")
            }
        }

        fun sendLed() { cmdChar?.let { write(it, Sw2.led(slot), noResponse = true) } }

        fun rumble(on: Boolean) {
            val c = cmdChar ?: return
            if (on == rumbleSent) return // coalesce: games can toggle faster than BLE writes go out
            rumbleSent = on
            if (on) rumbleOn++
            write(c, Sw2.rumble(on), noResponse = true)
        }

        private fun write(c: BluetoothGattCharacteristic, data: ByteArray, noResponse: Boolean = false) = enqueue {
            c.writeType = if (noResponse || c.properties and PROPERTY_WRITE == 0)
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = data
            if (gatt?.writeCharacteristic(c) != true) { log("Write ${name(c)} rejected by Android"); next() }
        }

        private fun subscribe(c: BluetoothGattCharacteristic) = enqueue {
            val g = gatt
            val d = c.getDescriptor(cccd)
            if (g == null || d == null || !g.setCharacteristicNotification(c, true)) {
                log("Cannot subscribe ${name(c)}"); next(); return@enqueue
            }
            d.value = if (c.properties and PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            if (!g.writeDescriptor(d)) { log("Subscribe ${name(c)} rejected by Android"); next() }
        }

        private fun enqueue(op: () -> Unit) { ops.addLast(op); if (ops.size == 1) op() }
        private fun next() { ops.removeFirstOrNull(); ops.firstOrNull()?.invoke() }
    }

    private fun logGamepads() {
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            if (d.sources and (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK) == 0) continue
            log("Input device: ${d.name} id ${d.id} %04x:%04x controller #${d.controllerNumber}".format(d.vendorId, d.productId))
            if (!d.name.startsWith("NSO GameCube")) continue
            vibInfo = "Android vibrators: ${d.vibratorManager.vibratorIds.size} on ${d.name} %04x:%04x".format(d.vendorId, d.productId)
        }
    }

    /** Test rumble: vibrates every one of our virtual gamepads through Android, the way a game would. */
    fun androidRumble() {
        val pads = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }.filter { it.name.startsWith("NSO GameCube") }
        if (pads.isEmpty()) return log("Via Android: no NSO GameCube input device")
        for (d in pads) {
            val ids = d.vibratorManager.vibratorIds
            log("Via Android: ${d.name} id ${d.id} controller #${d.controllerNumber} has ${ids.size} vibrator(s)")
            if (ids.isNotEmpty()) d.vibratorManager.defaultVibrator.vibrate(VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    /** Direct BLE rumble test (Logs screen): every connected controller. */
    fun rumbleAll(on: Boolean) = pads.forEach { it?.rumble(on) }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, i: Intent) {
            val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            val pad = pads.firstOrNull { it?.device?.address == d?.address } ?: return
            val from = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
            val to = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
            pad.log("Bond state ${bondName(from)} -> ${bondName(to)}")
        }
    }

    private fun ui(block: () -> Unit) { main.post(block) }
    private fun name(c: BluetoothGattCharacteristic) = "0x%04X".format(c.instanceId)
    private fun bondName(s: Int) = mapOf(10 to "none", 11 to "bonding", 12 to "bonded")[s] ?: "$s"
    private fun authHint(status: Int) =
        if (status == 5 || status == 15) " (controller wants encryption, Android should start pairing)" else ""

    private fun props(c: BluetoothGattCharacteristic) = listOf(
        BluetoothGattCharacteristic.PROPERTY_READ to "read", PROPERTY_WRITE to "write",
        PROPERTY_WRITE_NO_RESPONSE to "write-nr", PROPERTY_NOTIFY to "notify", PROPERTY_INDICATE to "indicate",
    ).filter { c.properties and it.first != 0 }.joinToString(",") { it.second }

    fun log(msg: String) {
        Log.d("NsoGc", msg)
        logText.append(msg).append('\n')
        ui?.onLog(msg)
    }
}
