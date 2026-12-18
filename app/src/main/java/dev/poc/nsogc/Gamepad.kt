package dev.poc.nsogc

import android.os.SystemClock
import android.system.OsConstants
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sign

/**
 * Virtual gamepad through /dev/uinput, which is world-writable on the Thor (no root needed).
 * Neutral USB IDs (pid.codes test VID/PID 1209:0001); evdev codes match the standard Android gamepad
 * layout: X/Y = left stick, Z/Rz = right stick, Brake/Gas = L/R triggers. It also accepts rumble
 * (FF_RUMBLE): requests come back on the same file descriptor and are read on a background thread.
 * Button mapping follows the PC app (controller_constants.py BUTTON_MAPPING).
 */
class UinputGamepad(onRumble: (Boolean) -> Unit, onFf: (String) -> Unit) : Closeable {
    private val fd = Uinput.open(NAME, 0x1209, 0x0001)
        .also { if (it < 0) throw IOException("/dev/uinput: ${OsConstants.errnoName(-it)}") }
    var lastReport = ByteArray(13) // kept for the debug readout
        private set
    @Volatile private var running = true

    init {
        Thread({
            val rumble = Rumble()
            var on = false
            while (running) {
                val r = Uinput.readFf(fd, 20)
                val now = SystemClock.uptimeMillis()
                when (r[0]) {
                    1 -> { rumble.upload(r[1], r[2], r[3], r[4]); onFf("FF upload #${r[1]} strong ${r[2]} weak ${r[3]} ${r[4]} ms") }
                    2 -> { rumble.erase(r[1]); onFf("FF erase #${r[1]}") }
                    3 -> { rumble.play(r[1], r[2], now); onFf("FF ${if (r[2] > 0) "play" else "stop"} #${r[1]}") }
                    0 -> {}
                    else -> { onFf("FF read failed: ${OsConstants.errnoName(-r[0])}"); break }
                }
                val want = rumble.active(now)
                if (want != on) { on = want; onRumble(on) }
            }
            if (on) onRumble(false)
            Uinput.close(fd) // closed here so a blocked poll never races the close
        }, "uinput-ff").apply { isDaemon = true; start() }
    }

    /** ranges: the feeding controller's stick calibration (LX LY RX RY), which stays with that controller on a swap. */
    fun send(s: Sw2.State, ranges: List<StickRange>, clickOnly: Boolean = false) {
        lastReport = Gamepad.report(s, ranges, clickOnly)
        val err = Uinput.write(fd, Gamepad.events(lastReport))
        if (err < 0) throw IOException("uinput write: ${OsConstants.errnoName(-err)}")
    }

    override fun close() { running = false }

    companion object { const val NAME = "NSO GameCube Controller (virtual)" }
}

/** Which uploaded rumble effects are playing; Android sends a length with each effect and may not send a stop. */
class Rumble {
    private val effects = HashMap<Int, IntArray>() // id -> strong, weak, length ms
    private val playing = HashMap<Int, Long>()     // id -> end time (uptime ms)

    fun upload(id: Int, strong: Int, weak: Int, lengthMs: Int) { effects[id] = intArrayOf(strong, weak, lengthMs) }
    fun erase(id: Int) { effects.remove(id); playing.remove(id) }
    fun play(id: Int, count: Int, now: Long) {
        val e = effects[id] ?: return
        if (count > 0) playing[id] = if (e[2] > 0) now + e[2] else Long.MAX_VALUE else playing.remove(id)
    }
    fun active(now: Long): Boolean {
        playing.values.removeIf { it <= now }
        return playing.keys.any { effects[it]!!.let { e -> e[0] > 0 || e[1] > 0 } }
    }
}

object Uinput {
    init { System.loadLibrary("nsogc") }
    @JvmStatic external fun open(name: String, vendor: Int, product: Int): Int
    @JvmStatic external fun write(fd: Int, events: IntArray): Int
    @JvmStatic external fun readFf(fd: Int, timeoutMs: Int): IntArray
    @JvmStatic external fun close(fd: Int)
}

/** Maps a raw 12-bit stick axis to -32767..32767. */
// Until the controller's own calibration arrives (read from its flash after connecting), the range
// is learned: fixed center 2048 with a deadzone covering this controller's center offsets (up to ~80
// counts measured), and a reach that starts at 1000 and grows to what the stick really reaches.
class StickRange {
    var center = 2048
        private set
    var neg = 1000
        private set
    var pos = 1000
        private set
    var calibrated = false
        private set

    /** Uses the controller's calibration; returns false (and keeps learning) if the values look wrong. */
    fun calibrate(center: Int, reachPos: Int, reachNeg: Int): Boolean {
        if (center !in 1500..2600 || reachPos !in 500..2047 || reachNeg !in 500..2047) return false
        this.center = center; pos = reachPos; neg = reachNeg; calibrated = true
        return true
    }

    fun scale(raw: Int): Int {
        val d = raw - center
        // Deflections beyond MAX_LEARN are bogus (a startup report with zeros once set the range to 2048)
        if (!calibrated && d in pos + 1..MAX_LEARN) pos = d
        if (!calibrated && -d in neg + 1..MAX_LEARN) neg = -d
        val dz = if (calibrated) CALIBRATED_DEADZONE else DEADZONE
        val range = (if (d >= 0) pos else neg) - dz
        val mag = (abs(d) - dz).coerceAtLeast(0)
        return (d.sign * mag * 32767 / range).coerceIn(-32767, 32767)
    }

    companion object {
        const val DEADZONE = 90
        // shortcut: small fixed deadzone for rest jitter (~10 counts seen) once the true center is known
        const val CALIBRATED_DEADZONE = 40
        const val MAX_LEARN = 1500
    }
}

object Gamepad {
    // GC button name -> report bit = evdev code - 304: 0 BTN_A, 1 BTN_B, 3 BTN_X, 4 BTN_Y, 6 BTN_TL (L1),
    // 7 BTN_TR (R1), 8 BTN_TL2 (L2), 9 BTN_TR2 (R2), 10 BTN_SELECT, 11 BTN_START, 13 BTN_THUMBL, 14 BTN_THUMBR.
    // L/R are the trigger end-clicks; their analog values go on Brake/Accelerator.
    private val BUTTON_BITS = mapOf(
        "A" to 0, "B" to 1, "X" to 3, "Y" to 4, "ZL" to 6, "Z" to 7, "L" to 8, "R" to 9,
        "Capture" to 10, "Start" to 11, "Home" to 13, "Chat" to 14,
    )

    fun report(s: Sw2.State, r: List<StickRange>, clickOnly: Boolean = false): ByteArray {
        val buttons = s.buttons.mapNotNull(BUTTON_BITS::get).fold(0) { acc, bit -> acc or (1 shl bit) }
        val dx = (if ("Right" in s.buttons) 1 else 0) - (if ("Left" in s.buttons) 1 else 0)
        val dy = (if ("Down" in s.buttons) 1 else 0) - (if ("Up" in s.buttons) 1 else 0)
        val hat = HAT.indexOf(dx to dy)
        return le(13)
            .putShort(buttons.toShort())
            .put((if (hat < 0) 8 else hat).toByte()) // 8 = centered (null state)
            .putShort(r[0].scale(s.lx).toShort()).putShort((-r[1].scale(s.ly)).toShort()) // controller Y grows upward, HID downward
            .putShort(r[2].scale(s.rx).toShort()).putShort((-r[3].scale(s.ry)).toShort()) // right stick on Z/Rz
            .put(trigger(s.lt, "L" in s.buttons, clickOnly).toByte())
            .put(trigger(s.rt, "R" in s.buttons, clickOnly).toByte())
            .array()
    }

    // shortcut: fixed trigger range, rest up to 40 (measured 26-35) so the axis rests at exactly 0,
    // full ~230 (click at ~230). Add per-controller calibration if triggers feel off.
    // clickOnly: the axis stays 0 until the click (digital triggers; L2/R2 come from the click bits either way).
    fun trigger(raw: Int, fullClick: Boolean, clickOnly: Boolean = false) = when {
        fullClick -> 255
        clickOnly -> 0
        else -> ((raw - 40) * 255 / (230 - 40)).coerceIn(0, 255)
    }

    private val HAT = listOf(0 to -1, 1 to -1, 1 to 0, 1 to 1, 0 to 1, -1 to 1, -1 to 0, -1 to -1)

    /** The report as evdev (type, code, value) triples; the kernel drops values that didn't change. */
    fun events(report: ByteArray): IntArray {
        val r = ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN)
        val buttons = r.getShort(0).toInt()
        val (hx, hy) = HAT.getOrElse(r.get(2).toInt()) { 0 to 0 }
        val out = ArrayList<Int>(3 * 23)
        fun ev(type: Int, code: Int, value: Int) { out += type; out += code; out += value }
        for (n in 0 until 15) ev(EV_KEY, BTN_A + n, (buttons shr n) and 1)
        ev(EV_ABS, 0x00, r.getShort(3).toInt()) // ABS_X
        ev(EV_ABS, 0x01, r.getShort(5).toInt()) // ABS_Y
        ev(EV_ABS, 0x02, r.getShort(7).toInt()) // ABS_Z
        ev(EV_ABS, 0x05, r.getShort(9).toInt()) // ABS_RZ
        ev(EV_ABS, 0x0a, r.get(11).toInt() and 0xFF) // ABS_BRAKE (L)
        ev(EV_ABS, 0x09, r.get(12).toInt() and 0xFF) // ABS_GAS (R)
        ev(EV_ABS, 0x10, hx) // ABS_HAT0X
        ev(EV_ABS, 0x11, hy) // ABS_HAT0Y
        return out.toIntArray()
    }

    private const val EV_KEY = 1
    private const val EV_ABS = 3
    private const val BTN_A = 0x130

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}
