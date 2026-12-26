package com.brickemupy.android.cores.capybara

import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Calendar

/**
 * Tamagotchi Pix board peripherals ported faithfully from `tamagotchi-libretro/paradise/src/pix.rs`:
 * - I2C controller (`0x4001_1000`) + NXP PCF8563 real-time clock (address `0x51`)
 * - Sprite/palette LCD engine (`0x4005_0000..0x4005_8000`) + 60 Hz TE pulse (`0xB4`)
 * - 12 MHz PWM timers: backlight (`0x4000_3000`) and buzzer (`0x4000_6000`)
 */
class PixBoard {
    companion object {
        const val I2C_PAGE: Int = 0x4001_1000
        const val LCD_BASE: Int = 0x4005_0000
        const val LCD_END: Int = 0x4005_8000
        const val TIMER_BACKLIGHT: Int = 0x4000_3000
        const val TIMER_BUZZER: Int = 0x4000_6000

        private const val C_RX_NACK: Int = 1 shl 1
        private const val C_RX_ACK: Int = 1 shl 2
        private const val C_STOP: Int = 1 shl 4
        private const val C_START: Int = 1 shl 5

        private const val S_RX: Int = 1 shl 0
        private const val S_ACK: Int = 1 shl 1
        private const val S_NACK: Int = 1 shl 2
        private const val S_START: Int = 1 shl 4
        private const val S_DONE: Int = 1 shl 5

        private const val FRAME_CYCLES: Long = 1_600_000L // 60 Hz at 96 MHz
        private const val TIMER_CLOCK: Float = 12_000_000.0f

        private fun bcd(v: Int): Int = (((v / 10) shl 4) or (v % 10)) and 0xFF
        private fun unbcd(v: Int): Long = (((v ushr 4) and 0xF) * 10 + (v and 0xF)).toLong()

        private fun floorDiv(a: Long, b: Long): Long {
            var q = a / b
            if ((a xor b) < 0L && q * b != a) q--
            return q
        }

        private fun floorMod(a: Long, b: Long): Long = a - floorDiv(a, b) * b

        private fun civilFromDays(days: Long): Triple<Long, Int, Int> {
            val z = days + 719_468L
            val era = floorDiv(z, 146_097L)
            val doe = z - era * 146_097L
            val yoe = (doe - doe / 1460L + doe / 36_524L - doe / 146_096L) / 365L
            val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
            val mp = (5L * doy + 2L) / 153L
            val d = (doy - (153L * mp + 2L) / 5L + 1L).toInt()
            val m = (if (mp < 10L) mp + 3L else mp - 9L).toInt()
            val y = yoe + era * 400L + if (m <= 2) 1L else 0L
            return Triple(y, m, d)
        }

        private fun daysFromCivil(yIn: Long, m: Int, d: Int): Long {
            val y = if (m <= 2) yIn - 1L else yIn
            val era = floorDiv(y, 400L)
            val yoe = y - era * 400L
            val mp = (m + 9) % 12
            val doy = (153 * mp + 2) / 5 + d - 1
            val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy.toLong()
            return era * 146_097L + doe - 719_468L
        }
    }

    // ---- PCF8563 RTC (I2C 0x51) ----
    private val rtcRegs = ByteArray(16)
    private var rtcPtr: Int = 0
    private var rtcFirst: Boolean = true
    @Volatile
    var hostLocalUnixSec: Long = currentLocalUnixSec()
    private var hostSetRealtimeMs: Long = System.currentTimeMillis()
    var rtcAdjustSec: Long = 0L

    // ---- I2C Controller ----
    private val i2cRegs = IntArray(16)
    private var i2cStatus: Int = 0
    private var i2cAddressed: Boolean = false
    private var i2cTargetRtc: Boolean = false

    // ---- LCD Controller (0x4005_0000..0x4005_8000) ----
    val lcdRegs = IntArray((LCD_END - LCD_BASE) ushr 2)
    var lcdCycles: Long = 0L

    // ---- PWM Timers: [0] backlight (0x4000_3000), [1] buzzer (0x4000_6000) ----
    private val timerBacklight = IntArray(16)
    private val timerBuzzer = IntArray(16)

    private fun currentLocalUnixSec(): Long {
        val cal = Calendar.getInstance()
        val nowMs = cal.timeInMillis
        val tzOffsetMs = cal.timeZone.getOffset(nowMs)
        return (nowMs + tzOffsetMs) / 1000L
    }

    fun syncClock(year: Int, month: Int, day: Int, hour24: Int, minute: Int, second: Int) {
        val target = daysFromCivil(year.toLong(), month.coerceIn(1, 12), day.coerceIn(1, 31)) * 86_400L +
            hour24.coerceIn(0, 23) * 3600L + minute.coerceIn(0, 59) * 60L + second.coerceIn(0, 59)
        hostLocalUnixSec = target
        hostSetRealtimeMs = System.currentTimeMillis()
        rtcAdjustSec = 0L
        rtcLatch()
    }

    private fun rtcLocalNow(): Long {
        val elapsedSec = ((System.currentTimeMillis() - hostSetRealtimeMs) / 1000L).coerceAtLeast(0L)
        return hostLocalUnixSec + elapsedSec + rtcAdjustSec
    }

    private fun rtcLatch() {
        val t = rtcLocalNow()
        val days = floorDiv(t, 86_400L)
        val secs = floorMod(t, 86_400L).toInt()
        val (y, mo, d) = civilFromDays(days)
        rtcRegs[2] = bcd(secs % 60).toByte()
        rtcRegs[3] = bcd((secs / 60) % 60).toByte()
        rtcRegs[4] = bcd(secs / 3600).toByte()
        rtcRegs[5] = bcd(d).toByte()
        rtcRegs[6] = floorMod(days + 4L, 7L).toByte()
        rtcRegs[7] = (bcd(mo) or if (y >= 2100L) 0x80 else 0).toByte()
        rtcRegs[8] = bcd((floorMod(y, 100L)).toInt()).toByte()
    }

    private fun rtcCommit() {
        val s = unbcd(rtcRegs[2].toInt() and 0x7F)
        val mi = unbcd(rtcRegs[3].toInt() and 0x7F)
        val h = unbcd(rtcRegs[4].toInt() and 0x3F)
        val d = unbcd(rtcRegs[5].toInt() and 0x3F).coerceAtLeast(1L).toInt()
        val mo = unbcd(rtcRegs[7].toInt() and 0x1F).coerceIn(1L, 12L).toInt()
        val y = 2000L + unbcd(rtcRegs[8].toInt() and 0xFF) + if ((rtcRegs[7].toInt() and 0x80) != 0) 100L else 0L
        val wanted = daysFromCivil(y, mo, d) * 86_400L + h * 3600L + mi * 60L + s
        val baseNow = hostLocalUnixSec + ((System.currentTimeMillis() - hostSetRealtimeMs) / 1000L).coerceAtLeast(0L)
        rtcAdjustSec = wanted - baseNow
    }

    fun reset() {
        i2cRegs.fill(0)
        i2cStatus = 0
        i2cAddressed = false
        i2cTargetRtc = false
        lcdRegs.fill(0)
        lcdCycles = 0L
        timerBacklight.fill(0)
        timerBuzzer.fill(0)
    }

    fun claimsPage(page: Int): Boolean =
        page == I2C_PAGE ||
            (page >= LCD_BASE && page < LCD_END) ||
            page == TIMER_BACKLIGHT ||
            page == TIMER_BUZZER

    fun tick(cycles: Long) {
        lcdCycles = cycles
    }

    fun toneHz(): Float {
        val running = (timerBuzzer[0] and 1) != 0 && timerBuzzer[0x34 ushr 2] != 0
        val period = timerBuzzer[0x24 ushr 2].toLong() and 0xFFFF_FFFFL
        if (!running || period == 0L) return 0.0f
        val hz = TIMER_CLOCK / period.toFloat()
        return if (hz in 20.0f..12_000.0f) hz else 0.0f
    }

    fun readU32(addr: Int): Int {
        if (addr >= LCD_BASE && addr < LCD_END) {
            val off = addr - LCD_BASE
            if (off >= 0x1000) return lcdRegs[off ushr 2]
            if (off == 0xB4) {
                val te = (lcdCycles % FRAME_CYCLES) < (FRAME_CYCLES / 10L)
                return if (te) 2 else 0
            }
            return 0
        }
        val page = addr and 0xFFF.inv()
        val off = addr and 0xFFF
        if (page == TIMER_BACKLIGHT) return if (off < 0x40) timerBacklight[off ushr 2] else 0
        if (page == TIMER_BUZZER) return if (off < 0x40) timerBuzzer[off ushr 2] else 0
        return when (off) {
            0x04 -> i2cStatus
            0x0C -> i2cRegs[3]
            in 0 until 0x40 -> i2cRegs[off ushr 2]
            else -> 0
        }
    }

    fun writeU32(addr: Int, value: Int) {
        if (addr >= LCD_BASE && addr < LCD_END) {
            val off = addr - LCD_BASE
            lcdRegs[off ushr 2] = value
            return
        }
        val page = addr and 0xFFF.inv()
        val off = addr and 0xFFF
        if (page == TIMER_BACKLIGHT || page == TIMER_BUZZER) {
            if (off < 0x40) {
                val arr = if (page == TIMER_BACKLIGHT) timerBacklight else timerBuzzer
                arr[off ushr 2] = when (off) {
                    0 -> value and 2.inv()
                    0x3C -> 0
                    else -> value
                }
            }
            return
        }
        when (off) {
            0x00 -> {
                if ((value and C_START) != 0) {
                    i2cAddressed = false
                    i2cTargetRtc = false
                    i2cStatus = S_START or S_DONE
                }
                if ((value and (C_RX_ACK or C_RX_NACK)) != 0) {
                    val b = if (i2cTargetRtc) {
                        val v = rtcRegs[rtcPtr].toInt() and 0xFF
                        rtcPtr = (rtcPtr + 1) and 0xF
                        v
                    } else 0xFF
                    i2cRegs[3] = b
                    i2cStatus = S_DONE or S_RX
                }
                if ((value and C_STOP) != 0) {
                    i2cTargetRtc = false
                    i2cAddressed = false
                    i2cStatus = S_DONE
                }
                i2cRegs[0] = value and (C_START or C_STOP or C_RX_ACK or C_RX_NACK).inv()
            }
            0x08 -> {
                val b = value and 0xFF
                if (!i2cAddressed) {
                    i2cAddressed = true
                    i2cTargetRtc = ((b ushr 1) == 0x51)
                    if (i2cTargetRtc) {
                        rtcFirst = (b and 1) == 0
                        rtcLatch()
                        i2cStatus = S_DONE or S_ACK
                    } else {
                        i2cStatus = S_DONE or S_NACK
                    }
                } else {
                    if (i2cTargetRtc) {
                        if (rtcFirst) {
                            rtcPtr = b and 0xF
                            rtcFirst = false
                        } else {
                            rtcRegs[rtcPtr] = b.toByte()
                            if (rtcPtr in 2..8) rtcCommit()
                            rtcPtr = (rtcPtr + 1) and 0xF
                        }
                        i2cStatus = S_DONE or S_ACK
                    } else {
                        i2cStatus = S_DONE or S_NACK
                    }
                }
                i2cRegs[2] = value
            }
            in 0 until 0x40 -> i2cRegs[off ushr 2] = value
        }
    }

    private fun lcdU16(addr: Int): Int {
        val off = addr - LCD_BASE
        val w = lcdRegs[off ushr 2]
        return (w ushr ((off and 2) shl 3)) and 0xFFFF
    }

    /**
     * Composes the 128x128 Tamagotchi Pix frame from sprite table (`0x4005_6800`),
     * BGR555 palettes (`0x4005_4800`), and character RAM (`sram` / `extRam`) into ARGB8888.
     */
    fun renderArgb8888(sram: ByteArray, extRam: ByteArray, outPixels: IntArray) {
        if (outPixels.size < 128 * 128) return
        val white = 0xFFFF_FFFF.toInt()
        for (i in 0 until 128 * 128) outPixels[i] = white

        val charBase = lcdRegs[0x4C ushr 2]
        val cx = 64
        val cy = 64
        for (i in 0 until 256) {
            val e = 0x4005_6800 + i * 8
            val chr = lcdU16(e)
            val w1 = lcdU16(e + 2)
            val w2 = lcdU16(e + 4)
            val w3 = lcdU16(e + 6)
            if ((w3 and 0x8000) == 0) continue

            var x = w1 and 0x3FF
            if ((w3 and 0x40) != 0) x -= 1024
            var y = w2 and 0x3FF
            if (y >= 512) y -= 1024

            val w = 8 shl ((w2 ushr 10) and 7)
            val h = 8 shl ((w2 ushr 13) and 7)
            val bpp = when (w3 and 3) {
                0 -> 2
                2 -> 8
                else -> 4
            }
            val pal = (w3 ushr 8) and 15
            val bytes = (w * h * bpp) ushr 3
            val base = charBase + chr * bytes
            val sx = cx + x - (w ushr 1)
            val sy = cy - y - (h ushr 1)
            val pixMask = (1 shl bpp) - 1
            val palBase = if (bpp < 8) pal * 16 else pal * 256

            for (yy in 0 until h) {
                val py = sy + yy
                if (py !in 0..127) continue
                val rowOff = py * 128
                for (xx in 0 until w) {
                    val px = sx + xx
                    if (px !in 0..127) continue
                    val bit = (yy * w + xx) * bpp
                    val addr = base + (bit ushr 3)
                    val byteVal = when {
                        addr >= 0x1800_0000 && addr < 0x1808_0000 -> {
                            val idx = addr - 0x1800_0000
                            if (idx < sram.size) sram[idx].toInt() and 0xFF else 0
                        }
                        addr >= 0x3000_0000 -> {
                            val idx = addr - 0x3000_0000
                            if (idx in extRam.indices) extRam[idx].toInt() and 0xFF else 0
                        }
                        else -> 0
                    }
                    val v = (byteVal ushr (bit and 7)) and pixMask
                    val idx = palBase + v
                    val palAddr = 0x4005_4800 + idx * 2
                    if (palAddr >= LCD_END - 1) continue
                    val col = lcdU16(palAddr)
                    if ((col and 0x8000) != 0) continue
                    // BGR555 -> ARGB8888
                    val r5 = col and 31
                    val g5 = (col ushr 5) and 31
                    val b5 = (col ushr 10) and 31
                    val r = (r5 shl 3) or (r5 ushr 2)
                    val g = (g5 shl 3) or (g5 ushr 2)
                    val b = (b5 shl 3) or (b5 ushr 2)
                    outPixels[rowOff + px] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
    }

    fun writeState(out: DataOutputStream) {
        out.write(rtcRegs)
        out.writeInt(rtcPtr)
        out.writeBoolean(rtcFirst)
        out.writeLong(rtcAdjustSec)
        for (v in i2cRegs) out.writeInt(v)
        out.writeInt(i2cStatus)
        out.writeBoolean(i2cAddressed)
        out.writeBoolean(i2cTargetRtc)
        out.writeLong(lcdCycles)
        for (v in lcdRegs) out.writeInt(v)
        for (v in timerBacklight) out.writeInt(v)
        for (v in timerBuzzer) out.writeInt(v)
    }

    fun readState(inp: DataInputStream) {
        inp.readFully(rtcRegs)
        rtcPtr = inp.readInt()
        rtcFirst = inp.readBoolean()
        rtcAdjustSec = inp.readLong()
        for (i in i2cRegs.indices) i2cRegs[i] = inp.readInt()
        i2cStatus = inp.readInt()
        i2cAddressed = inp.readBoolean()
        i2cTargetRtc = inp.readBoolean()
        lcdCycles = inp.readLong()
        for (i in lcdRegs.indices) lcdRegs[i] = inp.readInt()
        for (i in timerBacklight.indices) timerBacklight[i] = inp.readInt()
        for (i in timerBuzzer.indices) timerBuzzer[i] = inp.readInt()
    }
}
