package dev.poc.nsogc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Sw2Test {
    @Test fun decodesButtonsSticksAndTriggers() {
        val r = ByteArray(63)
        r[0] = 7
        r[2] = 0x03 // B, A
        r[3] = 0x08 // D-pad up
        r[4] = 0x01 // Home
        r[5] = 0x00; r[6] = 0xF8.toByte(); r[7] = 0x7F // LX 0x800, LY 0x7FF
        r[8] = 0xFF.toByte(); r[9] = 0x0F; r[10] = 0x00 // RX 0xFFF, RY 0x000
        r[12] = 0x22; r[13] = 0xF0.toByte()

        val s = Sw2.decode(r)!!
        assertEquals(7, s.counter)
        assertEquals(listOf("B", "A", "Up", "Home"), s.buttons)
        assertEquals(listOf(0x800, 0x7FF, 0xFFF, 0x000), listOf(s.lx, s.ly, s.rx, s.ry))
        assertEquals(0x22, s.lt)
        assertEquals(0xF0, s.rt)
    }

    @Test fun ignoresOtherReportSizes() {
        assertNull(Sw2.decode(ByteArray(62)))
    }

    @Test fun matchesNintendoByCompanyIdOrMacPrefix() {
        assertEquals(true, Sw2.isNintendo("11:22:33:44:55:66", listOf(0x0553)))
        assertEquals(true, Sw2.isNintendo("98:b6:e9:01:02:03", emptyList()))
        assertEquals(false, Sw2.isNintendo("11:22:33:44:55:66", listOf(0x004C)))
    }

    private fun calBytes() = byteArrayOf(0xF8.toByte(), 0xB7.toByte(), 0x81.toByte(), 0xE2.toByte(), 0xE4.toByte(), 0x4C, 0xBA.toByte(), 0x64, 0x4A)

    @Test fun flashReadPutsAddressLittleEndianAtTheEnd() {
        val c = Sw2.flashRead(0x1FC040)
        org.junit.Assert.assertEquals(16, c.size)
        org.junit.Assert.assertEquals(listOf(0x40, 0xC0, 0x1F, 0x00), c.takeLast(4).map { it.toInt() and 0xFF })
    }

    @Test fun factoryStickCalibrationIsAtOffset0x28() {
        val response = ByteArray(0x10 + 0x40).also { it[0] = 0x02; calBytes().copyInto(it, 0x10 + 0x28) }
        val cal = Sw2.stickCalibration(Sw2.FACTORY_LEFT, Sw2.flashData(response)!!)!!
        org.junit.Assert.assertArrayEquals(intArrayOf(2040, 2075, 1250, 1230, 1210, 1190), cal)
    }

    @Test fun userCalibrationNeedsMagic() {
        val block = ByteArray(0x40).also { calBytes().copyInto(it, 2) }
        org.junit.Assert.assertNull(Sw2.stickCalibration(Sw2.USER_LEFT, block))
        block[0] = 0xB2.toByte(); block[1] = 0xA1.toByte()
        org.junit.Assert.assertEquals(2040, Sw2.stickCalibration(Sw2.USER_LEFT, block)!![0])
    }

    @Test fun inputReportsAreNotFlashResponses() {
        org.junit.Assert.assertNull(Sw2.flashData(ByteArray(63).also { it[0] = 0x02 }))
    }

    @Test fun playerLedMasks() {
        assertEquals(listOf(0x01, 0x03, 0x05, 0x06), (0..3).map { Sw2.led(it)[8].toInt() })
        assertEquals(listOf(0x09, 0x91, 0x01, 0x07), Sw2.led(1).take(4).map { it.toInt() and 0xFF })
    }
}
