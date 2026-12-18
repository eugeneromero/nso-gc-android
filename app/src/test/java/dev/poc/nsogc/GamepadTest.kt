package dev.poc.nsogc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GamepadTest {
    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    @Test fun reportMapsButtonsHatSticksAndTriggers() {
        val s = Sw2.State(0, listOf("A", "Z", "Start", "Up", "Right", "L"), 2048, 3048, 1048, 2047, 32, 131)
        val r = le(Gamepad.report(s, List(4) { StickRange() }))
        assertEquals(13, r.capacity())
        assertEquals((1 shl 0) or (1 shl 7) or (1 shl 8) or (1 shl 11), r.getShort(0).toInt()) // A, R1, L2, Start
        assertEquals(1, r.get(2).toInt()) // up-right
        assertEquals(0, r.getShort(3).toInt())
        assertEquals(-32767, r.getShort(5).toInt()) // full up -> HID minimum
        assertEquals(-32767, r.getShort(7).toInt()) // full left
        assertEquals(0, r.getShort(9).toInt())      // 1 count below center: inside the deadzone
        assertEquals(255, r.get(11).toInt() and 0xFF) // L click = full
        assertEquals(122, r.get(12).toInt() and 0xFF)
    }

    @Test fun triggerRestsAtZero() {
        listOf(26, 33, 35, 40).forEach { assertEquals(0, Gamepad.trigger(it, false)) }
        assertEquals(255, Gamepad.trigger(230, false))
        assertEquals(255, Gamepad.trigger(200, true))
    }

    @Test fun clickOnlyTriggerIsZeroUntilTheClick() {
        assertEquals(0, Gamepad.trigger(220, false, clickOnly = true))
        assertEquals(255, Gamepad.trigger(220, true, clickOnly = true))
    }

    @Test fun centeredHatIsNullState() {
        val s = Sw2.State(0, listOf("Up", "Down"), 0, 0, 0, 0, 0, 0)
        assertEquals(8, Gamepad.report(s, List(4) { StickRange() })[2].toInt())
    }

    @Test fun stickRangeGrowsToLargestDeflection() {
        val r = StickRange()
        assertEquals(0, r.scale(2048 + 90))         // deadzone
        assertEquals(0, r.scale(2048 - 76))
        assertEquals(32767, r.scale(2048 + 1270))   // new maximum
        assertEquals(16383, r.scale(2048 + 680))    // halfway between deadzone edge and learned max
        assertEquals(-32767, r.scale(2048 - 1205))
    }

    @Test fun stickRangeIgnoresBogusDeflections() {
        val r = StickRange()
        assertEquals(-32767, r.scale(0))            // clamped, but must not widen the range
        assertEquals(1000, r.neg)
        assertEquals(-32767, r.scale(2048 - 1000))  // still full deflection at the real extent
    }

    @Test fun eventsCarryButtonsHatAxesAsEvdev() {
        val s = Sw2.State(0, listOf("A", "Chat", "Down", "Left"), 2048, 2048, 2048, 2048, 230, 32)
        val e = Gamepad.events(Gamepad.report(s, List(4) { StickRange() })).toList().chunked(3)
        fun value(type: Int, code: Int) = e.single { it[0] == type && it[1] == code }[2]
        assertEquals(1, value(1, 0x130))  // BTN_A
        assertEquals(1, value(1, 0x13e))  // BTN_THUMBR (Chat)
        assertEquals(0, value(1, 0x131))  // BTN_B
        assertEquals(255, value(3, 0x0a)) // ABS_BRAKE = L
        assertEquals(0, value(3, 0x09))   // ABS_GAS = R
        assertEquals(-1, value(3, 0x10))  // HAT0X left
        assertEquals(1, value(3, 0x11))   // HAT0Y down
        assertEquals(15 + 8, e.size)
    }

    @Test fun centeredHatSendsZero() {
        val e = Gamepad.events(Gamepad.report(Sw2.State(0, emptyList(), 2048, 2048, 2048, 2048, 0, 0), List(4) { StickRange() }))
            .toList().chunked(3)
        assertEquals(0, e.single { it[1] == 0x10 }[2])
        assertEquals(0, e.single { it[1] == 0x11 }[2])
    }

    @Test fun rumbleFollowsPlayStopAndLength() {
        val r = Rumble()
        r.upload(0, 0xFFFF, 0, 500)
        assertFalse(r.active(0))
        r.play(0, 1, 1000)
        assertTrue(r.active(1499))
        assertFalse(r.active(1500))  // length ran out without a stop
        r.play(0, 1, 2000); r.play(0, 0, 2100)
        assertFalse(r.active(2100))  // explicit stop
        r.upload(1, 0, 0, 0); r.play(1, 1, 0)
        assertFalse(r.active(0))     // zero magnitude is silence
        r.play(7, 1, 0)              // unknown id is ignored
        assertFalse(r.active(0))
    }

    @Test fun calibratedRangeUsesControllerCenterAndReach() {
        val r = StickRange()
        assertTrue(r.calibrate(2040, 1250, 1210))
        assertEquals(0, r.scale(2040 + 40))          // calibrated deadzone
        assertEquals(32767, r.scale(2040 + 1250))
        assertEquals(-32767, r.scale(2040 - 1210))
        r.scale(2040 + 1400)
        assertEquals(1250, r.pos)                     // no learning once calibrated
    }

    @Test fun implausibleCalibrationIsRejected() {
        val r = StickRange()
        assertFalse(r.calibrate(4095, 1250, 1210))
        assertFalse(r.calibrated)
    }
}
