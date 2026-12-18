package dev.poc.nsogc

// Byte sequences and report layout from NSO_GC_BLE_PROTOCOL.md and bleak_backend.py
// in RyanCopley/NSO-GameCube-Controller-Pairing-App (the path that works on Windows/macOS).
object Sw2 {
    // 0x037E is from the protocol doc, 0x0553 is Nintendo's Bluetooth SIG ID; the Linux backend
    // ignores both and matches the MAC prefix instead (bumble_backend.py _NINTENDO_OUIS).
    val NINTENDO_COMPANY_IDS = setOf(0x037E, 0x0553)
    val NINTENDO_OUIS = listOf("3C:A9:AB", "98:B6:E9", "7C:BB:8A", "58:2F:40", "D8:6B:F7", "04:03:D6", "A4:C0:E1", "40:F4:07")

    fun isNintendo(address: String, companyIds: Collection<Int>) =
        companyIds.any { it in NINTENDO_COMPANY_IDS } || NINTENDO_OUIS.any { address.uppercase().startsWith(it) }

    /** SPI flash read of device info; the PC app writes it to the first writable characteristic as a handshake. */
    val HANDSHAKE = bytes(0x02, 0x91, 0x01, 0x04, 0x00, 0x08, 0x00, 0x00, 0x40, 0x7E, 0x00, 0x00, 0x00, 0x30, 0x01, 0x00)
    val DEFAULT_REPORT = bytes(0x03, 0x91, 0x00, 0x0D, 0x00, 0x08, 0x00, 0x00, 0x01, 0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)
    val SET_INPUT_MODE = bytes(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x03, 0x30)
    // Player LEDs for slots 0..3 (players 1-4), as the Switch 2 lights them
    private val LED_MASKS = intArrayOf(0x01, 0x03, 0x05, 0x06)
    fun led(slot: Int) = bytes(0x09, 0x91, 0x01, 0x07, 0x00, 0x08, 0x00, 0x00, LED_MASKS[slot], 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)

    // SW2 vibration command on the command channel (bleak_backend.py send_rumble); the GC motor is on/off only
    fun rumble(on: Boolean) = bytes(0x0A, 0x91, 0x01, 0x02, 0x00, 0x04, 0x00, 0x00, if (on) 0x01 else 0x00, 0x00, 0x00, 0x00)

    /** SPI flash read of 64 bytes at [address]; the answer comes on the command response channel (0x001A). */
    fun flashRead(address: Int) = bytes(0x02, 0x91, 0x01, 0x04, 0x00, 0x08, 0x00, 0x00, 0x40, 0x7E, 0x00, 0x00) +
        ByteArray(4) { (address shr (8 * it)).toByte() }

    // Stick calibration blocks (layout from SDL's SDL_hidapi_switch2.c): factory data at block offset 0x28,
    // user data (set on a Switch 2) at offset 2 when the block starts with B2 A1.
    val FACTORY_LEFT = 0x13080
    val FACTORY_RIGHT = 0x130C0
    val USER_LEFT = 0x1FC040
    val USER_RIGHT = 0x1FC080

    /** A flash read response: 16-byte header, then the 64 data bytes. Input reports are always 63 bytes. */
    fun flashData(response: ByteArray): ByteArray? =
        if (response.size >= 0x10 + 0x31 && response[0] == 0x02.toByte()) response.copyOfRange(0x10, response.size) else null

    /** Stick calibration as [centerX, centerY, reachX+, reachY+, reachX-, reachY-], or null if absent. */
    fun stickCalibration(address: Int, block: ByteArray): IntArray? {
        val user = address == USER_LEFT || address == USER_RIGHT
        if (user && !(block[0] == 0xB2.toByte() && block[1] == 0xA1.toByte())) return null
        val o = if (user) 2 else 0x28
        fun u(i: Int) = block[o + i].toInt() and 0xFF
        fun x(i: Int) = u(i) or ((u(i + 1) and 0x0F) shl 8)
        fun y(i: Int) = (u(i + 1) shr 4) or (u(i + 2) shl 4)
        return intArrayOf(x(0), y(0), x(3), y(3), x(6), y(6))
    }

    private val BUTTONS = listOf(
        2 to listOf(0x01 to "B", 0x02 to "A", 0x04 to "Y", 0x08 to "X", 0x10 to "R", 0x20 to "Z", 0x40 to "Start"),
        3 to listOf(0x01 to "Down", 0x02 to "Right", 0x04 to "Left", 0x08 to "Up", 0x10 to "L", 0x20 to "ZL"),
        4 to listOf(0x01 to "Home", 0x02 to "Capture", 0x04 to "GR", 0x08 to "GL", 0x10 to "Chat"),
    )

    data class State(
        val counter: Int, val buttons: List<String>,
        val lx: Int, val ly: Int, val rx: Int, val ry: Int, val lt: Int, val rt: Int,
    )

    /** Decodes a 63-byte input report; returns null for any other size (unknown format). */
    fun decode(r: ByteArray): State? {
        if (r.size != 63) return null
        fun u(i: Int) = r[i].toInt() and 0xFF
        fun stickX(o: Int) = u(o) or ((u(o + 1) and 0x0F) shl 8)
        fun stickY(o: Int) = (u(o + 1) shr 4) or (u(o + 2) shl 4)
        val pressed = BUTTONS.flatMap { (i, bits) -> bits.filter { u(i) and it.first != 0 }.map { it.second } }
        return State(u(0), pressed, stickX(5), stickY(5), stickX(8), stickY(8), u(12), u(13))
    }

    fun hex(b: ByteArray, max: Int = 16) = b.take(max).joinToString(" ") { "%02X".format(it) } + if (b.size > max) " …" else ""

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
}
