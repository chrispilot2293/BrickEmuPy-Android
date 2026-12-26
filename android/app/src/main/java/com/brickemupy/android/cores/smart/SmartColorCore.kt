package com.brickemupy.android.cores.smart

import com.brickemupy.android.cores.KotlinColorCore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.sin

/**
 * Tamagotchi Smart (GeneralPlus GPL951 + u'nSP 2.0) emulator core in pure Kotlin (ART).
 *
 * Ported faithfully from `tamagotchi-libretro/src/smart.c` (GPLv3).
 * Features:
 *  - 128x128 full-color LCD (centered crop of GPL951 320x128 PPU raster)
 *  - 4-corner capacitive touch sensor (CTS channels 8..11: UL/UR/LL/LR) + single Home button
 *  - 16-channel GPL SPU (OKI ADPCM + 8/16-bit PCM) resampled 70312.5 Hz -> 44.1 kHz mono PCM
 *  - SPI Flash (up to 16 MiB, including 0x400-prefixed SmacardVer / NiziU dumps) with `SMSAVE01` dirty-sector saves
 *  - 32768 Hz serial RTC + wall-clock synchronization
 *  - Two-instance acoustic sound linking (Timer 1 speaker PWM -> peer's 24 kHz audio ADC microphone)
 */
class SmartColorCore(
    romBytes: ByteArray,
    savPath: String? = null
) : KotlinColorCore {

    companion object {
        private const val CLK = 48_000_000L
        private const val VB_CYC = CLK / 60L // 800,000 cycles per 60 Hz frame
        private const val RAMW = 0x2800
        private const val SECT = 4096
        private const val NSECT = (16 shl 20) / SECT // 4096 sectors
        private const val CTS_BASE = 400
        private const val CTS_TOUCH = 20
        private const val MIC_RATE = 8000L
        private const val AUDIO_OUT_RATE = 44100
        private const val AUDIO_SAMPLES_PER_FRAME = AUDIO_OUT_RATE / 60 // 735
        private const val STATE_MAGIC = 0x534D5354 // "SMST"
        private const val STATE_VERSION = 1

        private val T_CTL = intArrayOf(0x7A00, 0x7A08, 0x7A10, 0x7A18, 0x7A20, 0x7A21, 0x78E0, 0x78E8)
        private val T_PRE = intArrayOf(0x7A02, 0x7A0A, 0x7A12, 0x7A1A, 0x7A24, 0x7A25, 0x78E2, 0x78EA)
        private val T_CNT = intArrayOf(0x7A04, 0x7A0C, 0x7A14, 0x7A1C, 0x7A2A, 0x7A2B, 0x78E4, 0x78EC)
        private val FIXED_VECTORS = intArrayOf(
            0x9049, 0x904A, 0, 0x905F, 0x9060, 0x906F, 0x907C, 0x9095, 0x90DA, 0x9110, 0x9151
        )
        private val CTS_PAD_MAP = intArrayOf(2, 1, 0, 3)
        private val FLASH_JEDEC_ID = intArrayOf(0xC2, 0x20, 0x18)
        private val HEADER_MAGIC = "GP-SPIF-HEADER--".toByteArray(Charsets.US_ASCII)

        fun imageStart(data: ByteArray): Int {
            if (data.size >= 0x400000 && matchesHeader(data, 0)) return 0
            if (data.size >= 0x400400 && matchesHeader(data, 0x400)) return 0x400
            return -1
        }

        private fun matchesHeader(data: ByteArray, offset: Int): Boolean {
            if (offset + HEADER_MAGIC.size > data.size) return false
            for (i in HEADER_MAGIC.indices) {
                if (data[offset + i] != HEADER_MAGIC[i]) return false
            }
            return true
        }

        fun probe(data: ByteArray): Boolean =
            data.size <= (16 shl 20) && imageStart(data) >= 0

        fun create(romPath: String, savPath: String): SmartColorCore? {
            val f = File(romPath)
            if (!f.isFile || f.length() < 0x10000L) return null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
            if (!probe(bytes)) return null
            return SmartColorCore(bytes, savPath.takeIf { it.isNotBlank() })
        }
    }

    override val panelWidth: Int = 128
    override val panelHeight: Int = 128
    override val coreTag: String = "unsp-smart"

    private val flash: ByteArray
    private val rom: ByteArray
    private val flen: Int

    // Machine state
    private val ram = ShortArray(RAMW)
    private val io = ShortArray(0x1000)
    private val pal = ShortArray(0x400)
    private val spr = ShortArray(0x800)
    private var bank: Int = 0

    // Timers A..H
    private val tctl = IntArray(8)
    private val tpre = IntArray(8)
    private val tcnt = IntArray(8)
    private var tlast: Long = 0L

    // Timebase A..C
    private val tbctl = IntArray(3)
    private val tbnext = LongArray(3)

    // System DMA (2 channels)
    private val dmap = Array(2) { IntArray(8) }
    private var tftKick: Boolean = false
    private val dlat = BooleanArray(2)
    private var dstat: Int = 0

    // SPI flash controller
    private val fifo = ByteArray(64)
    private var nfifo: Int = 0
    private var ftx: Int = 0
    private var fwel: Boolean = false
    private var rxlatch: Int = 0
    private var faddr: Int = 0
    private var fcmd: Int = 0
    private var fstat: Int = 0
    private var fcr: Int = 0

    // Serial RTC (behind 0x79F0)
    private val rtc = ByteArray(256)
    private var rtcOff: Long = 0L
    private var rtcInit: Boolean = false
    private var rtcHalf: Long = 0L
    private var rtcRd: Int = 0

    // Video
    private var vstat: Int = 0
    private var nextVb: Long = 0L

    // Capacitive touch
    private var ctsFlag: Int = 0
    private var ctsDone: Long = 0L

    // Misc
    private var spi0T: Long = 0L
    private var halted: Boolean = false
    private var touchInternal: Int = 0
    private var homePressed: Boolean = false
    private var poweredOff: Boolean = false

    // Dirty flash sectors bitmap
    private val dirty = ByteArray(NSECT / 8)
    private var saveDirty: Boolean = false

    // Wall clock base
    private var wallBase: Long = 0L
    private var wallCyc: Long = 0L

    // Audio SPU + ring buffer
    private val spu = GplSpu()
    private var spuN: Long = 0L
    private val snd = ShortArray(8192)
    private var sndW: Int = 0
    private var sndR: Int = 0
    private var sndPos: Long = 0L
    private val pcmFrameOut = ShortArray(AUDIO_SAMPLES_PER_FRAME)
    private var hasPcmReady: Boolean = false

    // Microphone & acoustic link
    private var micNext: Long = 0L
    private var micFlag: Boolean = false
    private val toneT = LongArray(1024)
    private val tonePh = DoubleArray(1024)
    private val tonePer = IntArray(1024)
    private val toneOn = BooleanArray(1024)
    private var toneN: Int = 0
    private var lframe: Long = 0L
    private var fstart: Long = 0L
    private var adcT: Long = 0L
    private var thSnap: Int = 0
    private var thOk: Boolean = false

    @Volatile
    private var linkPeer: SmartColorCore? = null

    private val ppu = GplPpu()
    private val fbArgb = IntArray(128 * 128) { 0xFF000000.toInt() }

    private val ppuReadFn: (Int) -> Int = { a ->
        if (a < 0x9000) rd(a) else flashw(a - 0x9000)
    }

    private val spuReadFn: (Int) -> Int = { a ->
        if (a < 0x9000) rd(a) else flashw(a - 0x9000)
    }

    val cpu = UnspCpu(
        busRead = { a -> rd(a) },
        busWrite = { a, v -> wr(a, v) },
        vecRead = { n -> vector(n) }
    )

    init {
        val start = imageStart(romBytes)
        val effectiveStart = if (start >= 0) start else 0
        flen = maxOf(romBytes.size, 0x10000)
        flash = ByteArray(flen) { 0xFF.toByte() }
        val copyLen = (romBytes.size - effectiveStart).coerceIn(0, flen)
        System.arraycopy(romBytes, effectiveStart, flash, 0, copyLen)
        rom = flash.copyOf()

        // Default wall clock to current local epoch
        val cal = Calendar.getInstance()
        val localEpoch = localCalendarToEpoch(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND)
        )
        setWall(localEpoch)

        if (!savPath.isNullOrBlank()) {
            val f = File(savPath)
            if (f.isFile && f.length() >= 276) {
                runCatching { loadSaveBytes(f.readBytes()) }
            }
        }
        reset()
    }

    private fun localCalendarToEpoch(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(y, (mo - 1).coerceIn(0, 11), d.coerceIn(1, 31), h.coerceIn(0, 23), mi.coerceIn(0, 59), s.coerceIn(0, 59))
        return cal.timeInMillis / 1000L
    }

    private fun setWall(localEpoch: Long) {
        wallBase = localEpoch
        wallCyc = cpu.cycles
        rtcHalf = 0L
        if (!rtcInit) {
            rtcOff = -localEpoch * 32768L
            rtcInit = true
        }
    }

    private fun vector(n: Int): Int {
        if (n < 5 || n > 15) return 0
        if (n == 7) {
            return (flash[0x7C].toInt() and 0xFF) or ((flash[0x7D].toInt() and 0xFF) shl 8)
        }
        return FIXED_VECTORS[n - 5]
    }

    private fun flashw(woff: Int): Int {
        val b = ((woff.toLong() and 0xFFFFFFFFL) * 2L % flen.toLong()).toInt()
        val b1 = if (b + 1 < flen) b + 1 else 0
        return (flash[b].toInt() and 0xFF) or ((flash[b1].toInt() and 0xFF) shl 8)
    }

    private fun flashTouch(byteAddr: Int) {
        val sec = (byteAddr ushr 12) and (NSECT - 1)
        dirty[sec ushr 3] = (dirty[sec ushr 3].toInt() or (1 shl (sec and 7))).toByte()
        saveDirty = true
    }

    private fun linkNow(): Long = lframe * VB_CYC + (cpu.cycles - fstart)

    private fun tdiv(n: Int): Long = when (tctl[n] and 0xF) {
        0 -> if (n == 4 || n == 5) 128L else 256L
        1 -> 256L * 256L
        2 -> (CLK * 256L) / 32768L
        3 -> (CLK * 256L) / 8192L
        4 -> (CLK * 256L) / 4096L
        else -> 0L
    }

    private fun timersRun() {
        val now = cpu.cycles
        val last = tlast
        tlast = now
        if (now == last) return
        for (n in 0 until 8) {
            if ((tctl[n] and 0x2000) == 0) continue
            val dv = tdiv(n)
            if (dv == 0L) continue
            val k = (now * 256L) / dv
            val ticks = k - (last * 256L) / dv
            if (ticks <= 0L) continue
            val per = (0x10000 - tpre[n]).toLong()
            val toOf = (0x10000 - tcnt[n]).toLong()
            if (ticks >= toOf) {
                val r = (ticks - toOf) % per
                tctl[n] = tctl[n] or 0x8000
                tcnt[n] = (tpre[n] + r.toInt()) and 0xFFFF
                if (n == 5) {
                    adcT = linkNow() - (now - ((k - r) * dv + 255L) / 256L)
                }
            } else {
                tcnt[n] = (tcnt[n] + ticks.toInt()) and 0xFFFF
            }
        }
    }

    private fun timerNext(): Long {
        var best = Long.MAX_VALUE
        for (n in 0 until 8) {
            if ((tctl[n] and 0x6000) != 0x6000) continue
            val dv = tdiv(n)
            if (dv == 0L) continue
            val t = (((cpu.cycles * 256L) / dv + (0x10000 - tcnt[n])) * dv + 255L) / 256L
            if (t < best) best = t
        }
        return best
    }

    private fun tfind(table: IntArray, addr: Int): Int {
        for (n in 0 until 8) {
            if (table[n] == addr) return n
        }
        return -1
    }

    private fun tbPeriod(n: Int): Long {
        val which = (n shl 2) or (tbctl[n] and 3)
        return if (which != 0) CLK / (1L shl (which - 1)) else 0L
    }

    private fun tbRun() {
        for (n in 0 until 3) {
            if ((tbctl[n] and 0x2000) == 0) continue
            val p = tbPeriod(n)
            if (p == 0L) continue
            if (tbnext[n] == 0L) tbnext[n] = cpu.cycles + p
            while (cpu.cycles >= tbnext[n]) {
                tbctl[n] = tbctl[n] or 0x8000
                if (n == 2 && (tctl[7] and 0x2000) != 0) {
                    val dv7 = tdiv(7)
                    if (dv7 != 0L) {
                        val back = ((cpu.cycles - tbnext[n]) * 256L) / dv7
                        val per = (0x10000 - tpre[7]).toLong()
                        timersRun()
                        val v = ((tcnt[7] - tpre[7] + per - (back % per)) % per).toInt() + tpre[7]
                        thSnap = v and 0xFFFF
                        thOk = true
                    }
                }
                tbnext[n] += p
            }
        }
    }

    private fun hostSecs(): Long = wallBase + (cpu.cycles - wallCyc) / CLK

    private fun rtcCount(): Long {
        val sub = (((cpu.cycles - wallCyc) % CLK) * 32768L) / CLK
        return hostSecs() * 32768L + rtcOff + sub
    }

    private fun rtcReg48(base: Int): Long {
        var t = 0L
        for (k in 5 downTo 0) {
            t = (t shl 8) or (rtc[base + k].toLong() and 0xFFL)
        }
        return t
    }

    private fun rtcR(r: Int): Int {
        if (r == 0) return 0
        if (r == 1) return 1
        if (r in 0x30..0x35) {
            return ((rtcCount() ushr (8 * (r - 0x30))) and 0xFFL).toInt()
        }
        return rtc[r and 0xFF].toInt() and 0xFF
    }

    private fun rtcW(r: Int, v: Int) {
        val ri = r and 0xFF
        if (ri == 0x40) {
            rtc[0x40] = (rtc[0x40].toInt() and v).toByte()
            return
        }
        rtc[ri] = v.toByte()
        if (ri == 0x15) {
            rtcOff = rtcReg48(0x10) - hostSecs() * 32768L
            rtcInit = true
        }
        if (ri >= 0x90) saveDirty = true
    }

    private fun rtcNext(): Long = wallCyc + (rtcHalf + 1L) * (CLK / 2L)

    private fun rtcRun() {
        while (cpu.cycles >= rtcNext()) {
            rtcHalf++
            rtc[0x40] = (rtc[0x40].toInt() or 8).toByte()
            if ((rtcHalf and 1L) == 0L) {
                rtc[0x40] = (rtc[0x40].toInt() or 1).toByte()
            }
        }
        val al = rtcReg48(0x20)
        if (al != 0L && rtcCount() >= al) {
            rtc[0x40] = (rtc[0x40].toInt() or 2).toByte()
        }
    }

    private fun micRun() {
        if ((io[0x9B1].toInt() and 1) == 0) {
            micNext = 0L
            return
        }
        if (micNext == 0L) micNext = cpu.cycles + CLK / MIC_RATE
        while (cpu.cycles >= micNext) {
            micFlag = true
            micNext += CLK / MIC_RATE
        }
    }

    private fun toneUpdate() {
        val per = ((0x10000 - tpre[1]) * (tdiv(1) / 256L)).toInt()
        val on = (tctl[1] and 0x2000) != 0 && (io[0xA09].toInt() and 0xC000) != 0 && per >= 2
        val t = linkNow()
        var ph = 0.0
        if (toneN > 0) {
            val idx = (toneN - 1) and 1023
            if (toneOn[idx] == on && tonePer[idx] == per) return
            ph = tonePh[idx] + if (tonePer[idx] != 0) (t - toneT[idx]).toDouble() / tonePer[idx].toDouble() else 0.0
            ph -= ph.toLong().toDouble()
        }
        val wi = toneN and 1023
        toneT[wi] = t
        tonePh[wi] = ph
        tonePer[wi] = per
        toneOn[wi] = on
        toneN++
    }

    internal fun toneAt(t: Long): Int {
        var i = toneN
        var k = 0
        while (k < 1024 && i > 0) {
            val idx = (i - 1) and 1023
            if (toneT[idx] <= t) {
                if (!toneOn[idx]) return 0
                val ph = tonePh[idx] + (t - toneT[idx]).toDouble() / tonePer[idx].toDouble()
                return (sin(ph * 6.283185307179586) * 2500.0).toInt()
            }
            k++
            i--
        }
        return 0
    }

    private fun micInput(): Int {
        val peer = linkPeer ?: return 0
        var t = linkNow()
        if ((tctl[5] and 0x2000) != 0 && adcT <= t && (t - adcT) < 0x10000L) {
            t = adcT
        }
        val delay = 2L * VB_CYC
        if (t < 3L * VB_CYC) return 0
        return peer.toneAt(t - delay)
    }

    private fun irqUpdate() {
        val tb01 = ((tbctl[0] and 0xC000) == 0xC000) || ((tbctl[1] and 0xC000) == 0xC000)
        val tb2 = (tbctl[2] and 0xC000) == 0xC000
        var tm = false
        if (ctsDone != 0L && cpu.cycles >= ctsDone) {
            ctsDone = 0L
            ctsFlag = 1
        }
        for (n in 0 until 8) {
            if (n != 5 && (tctl[n] and 0xC000) == 0xC000) {
                tm = true
                break
            }
        }
        cpu.setIrq(UnspCpu.FIQ_LINE, (tctl[5] and 0xC000) == 0xC000)
        cpu.setIrq(UnspCpu.IRQ1_LINE, micFlag)
        cpu.setIrq(UnspCpu.IRQ4_LINE, tm || spu.beatIrq)
        cpu.setIrq(UnspCpu.IRQ5_LINE, (vstat and (io[0x062].toInt() and 0xFFFF)) != 0)
        cpu.setIrq(UnspCpu.IRQ6_LINE, tb2 || ctsFlag != 0)
        cpu.setIrq(UnspCpu.IRQ7_LINE, tb01 || ((rtc[0x40].toInt() and rtc[0x50].toInt()) != 0))
    }

    private fun dmaRd(a: Int): Int = if (a >= 0x400000) flashw(a - 0x9000) else rd(a)

    private fun dmaGo(ch: Int) {
        val p = dmap[ch]
        val mode = p[0]
        var src = (p[1] or (p[4] shl 16)) and 0x0FFFFFFF
        var dst = (p[2] or (p[5] shl 16)) and 0x0FFFFFFF
        val len = (p[3] or (p[6] shl 16)) and 0x0FFFFFFF
        val sd = when (mode and 0xA0) {
            0 -> 1
            0x20 -> -1
            else -> 0
        }
        val dd = when (mode and 0x50) {
            0 -> 1
            0x10 -> -1
            else -> 0
        }
        var i = 0
        while (i < len) {
            val v: Int
            if ((mode and 0x1000) != 0) {
                v = (dmaRd(src) and 0xFF) or ((dmaRd(src) and 0xFF) shl 8)
                i++
            } else {
                v = dmaRd(src)
            }
            src = (src + sd) and 0x0FFFFFFF
            if ((mode and 0x2000) != 0) {
                wr(dst, v and 0xFF)
                dst = (dst + dd) and 0x0FFFFFFF
                wr(dst, (v ushr 8) and 0xFF)
            } else {
                wr(dst, v)
            }
            dst = (dst + dd) and 0x0FFFFFFF
            i++
        }
        p[0] = p[0] and 0xF7
        for (k in 1 until 7) p[k] = 0
        dlat[ch] = false
        dstat = dstat or (1 shl ch)
    }

    private fun flashOut(): Int = when (fcmd) {
        0x03, 0x0B -> {
            val v = if (faddr in 0 until flen) flash[faddr].toInt() and 0xFF else 0xFF
            faddr++
            v
        }
        0x9F -> {
            val v = FLASH_JEDEC_ID[(faddr++) % 3]
            v
        }
        0x05 -> (fstat and 0xFC) or (if (fwel) 2 else 0)
        0x15 -> fcr and 0xFF
        else -> 0xFF
    }

    private fun spifcCmd(v: Int) {
        val para = io[0xB42].toInt() and 0xFFFF
        val rxbc = io[0xB48].toInt() and 0x1FF
        fcmd = v and 0xFF
        nfifo = 0
        ftx = 0
        faddr = if ((para and 0x1000) != 0) {
            0
        } else {
            (((io[0xB44].toInt() and 0xFFFF) shl 16) or (io[0xB43].toInt() and 0xFFFF)) and 0xFFFFFF
        }
        if (fcmd == 0x06) fwel = true
        if (fcmd == 0x04) fwel = false
        if ((fcmd == 0x20 || fcmd == 0xD8 || fcmd == 0x52) && fwel) {
            val sz = when (fcmd) {
                0x20 -> 4096
                0x52 -> 32768
                else -> 65536
            }
            val b = faddr and (sz - 1).inv()
            var k = b
            while (k < b + sz && k + SECT <= flen) {
                flash.fill(0xFF.toByte(), k, k + SECT)
                flashTouch(k)
                k += SECT
            }
            fwel = false
        }
        var i = 0
        while (i < rxbc && nfifo < 64) {
            fifo[nfifo++] = flashOut().toByte()
            i++
        }
    }

    private fun spifcTx(v: Int) {
        if (fcmd == 0x01) {
            if (ftx == 0) fstat = v and 0xFC
            else if (ftx == 1) fcr = v and 0xFF
            ftx++
            fwel = false
            return
        }
        if (fcmd == 0x02 && fwel) {
            if (faddr in 0 until flen) {
                flash[faddr] = (flash[faddr].toInt() and (v and 0xFF)).toByte()
                flashTouch(faddr)
            }
            faddr = (faddr and 0xFF.inv()) or ((faddr + 1) and 0xFF)
        }
    }

    private fun fifoPop(): Int {
        val r = fifo[0].toInt() and 0xFF
        if (nfifo > 0) {
            System.arraycopy(fifo, 1, fifo, 0, 63)
            nfifo--
        }
        return r
    }

    private fun ioRead(a: Int): Int {
        if (a in 0x7B80 until 0x7BC0) return spu.ctrlRead(a - 0x7B80)
        if (a in 0x7C00 until 0x7D00) return spu.chRead(a - 0x7C00)
        if (a in 0x7E00 until 0x7F00) return spu.phRead(a - 0x7E00)
        val v = io[a - 0x7000].toInt() and 0xFFFF
        when (a) {
            0x79A1 -> return if ((v and 0x40) != 0) (v or 0x8080) else v
            0x79A2 -> return 0x6000
            0x780F -> return 2
            0x7819 -> return v and 2.inv()
            0x7B40 -> return v or 0x8000 or (if (nfifo == 0) 0x4000 else 0) or 1
            0x7B46 -> return rxlatch
            0x79F4 -> return 1
            0x79F5 -> return rtcRd
            0x7063 -> return vstat
            0x7072 -> return 0
            0x707C -> return 0x8000
            0x7AC5 -> return ctsFlag
            0x7AC9 -> {
                val ch = (io[0xAC1].toInt() and 0xF) - 8
                val touched = ch in 0..3 && ((touchInternal ushr CTS_PAD_MAP[ch]) and 1) != 0
                return CTS_BASE + if (touched) CTS_TOUCH else 0
            }
            0x7880 -> return v and 1.inv()
            0x7868, 0x786E -> return if (homePressed) (v and 4.inv()) else (v or 4)
            0x7870 -> return if (cpu.cycles - spi0T > 2000L) (v or 0x1000) else (v and 0x1000.inv())
            0x79B4 -> return (micInput() and 0xFFFF) xor 0x8000
            0x79B3 -> return v or (if (micFlag) 0x8000 else 0)
            0x78A1 -> {
                var r = if (micFlag) 1 else 0
                for (n in 0 until 3) if ((tbctl[n] and 0x8000) != 0) r = r or (0x100 shl n)
                if (ctsFlag != 0) r = r or 0x80
                if ((rtc[0x40].toInt() and rtc[0x50].toInt()) != 0) r = r or 2
                return r
            }
            0x78A2 -> {
                timersRun()
                var r = 0
                for (n in 0 until 8) if ((tctl[n] and 0x8000) != 0) r = r or (0x100 shl n)
                return r
            }
            0x7ABF -> return dstat
            0x7AF0 -> return ((v ushr 8) or (v shl 8)) and 0xFFFF
            0x7AF1 -> return (((v ushr 4) and 0x0F0F) or ((v shl 4) and 0xF0F0)) and 0xFFFF
            0x7AF3 -> {
                var r = 0
                for (k in 0 until 16) if (((v ushr k) and 1) != 0) r = r or (0x8000 ushr k)
                return r
            }
        }
        if (a in 0x78B0..0x78B2) return tbctl[a - 0x78B0]
        if (a in 0x7A80 until 0x7A90) return dmap[(a ushr 3) and 1][a and 7]
        var n = tfind(T_CTL, a)
        if (n >= 0) {
            timersRun()
            return tctl[n]
        }
        n = tfind(T_PRE, a)
        if (n >= 0) return tpre[n]
        n = tfind(T_CNT, a)
        if (n >= 0) {
            timersRun()
            if (n == 7 && thOk) {
                thOk = false
                return thSnap
            }
            return tcnt[n] and 0xFFFF
        }
        return v
    }

    private fun ioWrite(a: Int, vIn: Int) {
        val v = vIn and 0xFFFF
        val old = io[a - 0x7000].toInt() and 0xFFFF
        io[a - 0x7000] = v.toShort()
        if (a in 0x7B80 until 0x7BC0) { spu.ctrlWrite(a - 0x7B80, v); return }
        if (a in 0x7C00 until 0x7D00) { spu.chWrite(a - 0x7C00, v); return }
        if (a in 0x7E00 until 0x7F00) { spu.phWrite(a - 0x7E00, v); return }
        when (a) {
            0x7803 -> {
                if ((old and 0x8000) != 0 && (v and 0x8000) == 0) {
                    poweredOff = true
                    cpu.icount = -1
                }
                return
            }
            0x7050 -> { if ((v and 1) != 0) tftKick = true; return }
            0x78A0 -> { io[0x8A0] = (old and v.inv()).toShort(); return }
            0x79B3 -> {
                if ((v and 0x8000) != 0) micFlag = false
                io[0x9B3] = (v and 0x7FFF).toShort()
                return
            }
            0x78AB -> { io[0x8AB] = (old and v.inv()).toShort(); return }
            0x7810 -> { bank = v; return }
            0x7B41 -> { spifcCmd(v); return }
            0x7B45 -> { spifcTx(v); return }
            0x7B46 -> {
                val lo = fifoPop()
                val hi = fifoPop()
                rxlatch = lo or (hi shl 8)
                return
            }
            0x780C -> { halted = true; cpu.icount = -1; return }
            0x7063 -> { vstat = vstat and v.inv(); return }
            0x7AC5 -> { ctsFlag = 0; return }
            0x7AC0 -> { if ((v and 0x8000) != 0 && (v and 1) != 0) ctsDone = cpu.cycles + 2000L; return }
            0x7ABF -> { dstat = dstat and v.inv(); return }
            0x79F3 -> {
                if ((v and 1) != 0) rtcW(io[0x9F1].toInt() and 0xFF, io[0x9F2].toInt() and 0xFF)
                if ((v and 2) != 0) rtcRd = rtcR(io[0x9F1].toInt() and 0xFF)
                return
            }
            0x7072 -> {
                val dst = io[0x071].toInt() and 0x3FF
                val sz = v and 0x3FF
                val srcBase = io[0x070].toInt() and 0xFFFF
                for (k in 0..sz) {
                    val d = rd(srcBase + k)
                    if (dst + k < 0x400) wr(0x7400 + dst + k, d)
                }
                io[0x072] = 0
                if ((io[0x062].toInt() and 4) != 0) vstat = vstat or 4
                return
            }
        }
        if (a in 0x7940 until 0x7950) spi0T = cpu.cycles
        if (a in 0x78B0..0x78B2) {
            val n = a - 0x78B0
            tbctl[n] = if ((v and 0x8000) != 0) (v and 0x7FFF) else ((tbctl[n] and 0x8000) or v)
            if ((v and 0x2000) != 0) {
                val p = tbPeriod(n)
                tbnext[n] = if (p != 0L) cpu.cycles + p else 0L
            }
            return
        }
        if (a in 0x7A80 until 0x7A90) {
            val ch = (a ushr 3) and 1
            val o = a and 7
            dmap[ch][o] = v
            if (o == 3) {
                dlat[ch] = true
                if ((dmap[ch][0] and 1) != 0) dmaGo(ch)
            }
            if (o == 0 && (v and 1) != 0 && dlat[ch]) dmaGo(ch)
            return
        }
        var n = tfind(T_CTL, a)
        if (n >= 0) {
            timersRun()
            var o = tctl[n]
            if ((v and 0x8000) != 0) o = o and 0x7FFF
            if ((v and 0x2000) != 0 && (o and 0x2000) == 0) {
                tcnt[n] = tpre[n]
            }
            tctl[n] = (o and 0x8000) or (v and 0x7FFF)
            if (n == 1) toneUpdate()
            return
        }
        n = tfind(T_PRE, a)
        if (n >= 0) {
            tpre[n] = v
            if (n == 1) toneUpdate()
        }
        if (a == 0x7A09) toneUpdate()
    }

    private fun rd(addrIn: Int): Int {
        val a = addrIn and 0x3FFFFF
        if (a < RAMW) return ram[a].toInt() and 0xFFFF
        if (a in 0x7300 until 0x7400) {
            val idx = ((a - 0x7300) or ((io[0x03A].toInt() and 0xC) shl 6)) and 0x3FF
            return pal[idx].toInt() and 0xFFFF
        }
        if (a in 0x7400 until 0x7800) {
            val idx = if ((io[0x07E].toInt() and 0xFFFF) == 1) {
                (a - 0x7400 + 0x400) and 0x7FF
            } else {
                a - 0x7400
            }
            return spr[idx].toInt() and 0xFFFF
        }
        if (a in 0x7000 until 0x8000) return ioRead(a)
        if (a < 0x9000) return 0
        if (a < 0x200000) return flashw(a - 0x9000)
        return flashw(a - 0x200000 + 0x1F7000 + (bank and 0x3F) * 0x200000)
    }

    private fun wr(addrIn: Int, vIn: Int) {
        val a = addrIn and 0x3FFFFF
        val v = vIn and 0xFFFF
        if (a < RAMW) { ram[a] = v.toShort(); return }
        if (a in 0x7300 until 0x7400) {
            val idx = ((a - 0x7300) or ((io[0x03A].toInt() and 0xC) shl 6)) and 0x3FF
            pal[idx] = v.toShort()
            return
        }
        if (a in 0x7400 until 0x7800) {
            val sel = io[0x07E].toInt() and 0xFFFF
            if (sel == 1) spr[(a - 0x7400 + 0x400) and 0x7FF] = v.toShort()
            else if (sel == 0) spr[a - 0x7400] = v.toShort()
            return
        }
        if (a in 0x7000 until 0x8000) {
            ioWrite(a, v)
            irqUpdate()
        }
    }

    private fun spuNext(): Long = ((spuN + 1L) * 2048L) / 3L

    private fun spuRun() {
        while (cpu.cycles >= spuNext()) {
            val v = spu.tick(spuReadFn)
            spuN++
            val nextW = (sndW + 1) and 8191
            if (nextW != sndR) {
                snd[sndW] = v
                sndW = nextW
            }
        }
    }

    private fun vblank() {
        vstat = vstat or 1
        if ((io[0x07F].toInt() and 1) == 0 || (!tftKick && (io[0x050].toInt() and 1) == 0)) {
            return
        }
        tftKick = false
        ppu.render128(ppuReadFn, io, pal, spr, fbArgb)
    }

    private fun powerOn() {
        val vb = nextVb
        reset()
        nextVb = vb
    }

    override fun reset() {
        val savedCyc = cpu.cycles
        val savedTouch = touchInternal
        val savedHome = homePressed

        ram.fill(0)
        io.fill(0)
        pal.fill(0)
        spr.fill(0)
        bank = 0
        tctl.fill(0); tpre.fill(0); tcnt.fill(0)
        tbctl.fill(0); tbnext.fill(0)
        dmap[0].fill(0); dmap[1].fill(0)
        tftKick = false
        dlat[0] = false; dlat[1] = false
        dstat = 0
        fifo.fill(0); nfifo = 0; ftx = 0; fwel = false
        rxlatch = 0; faddr = 0; fcmd = 0; fstat = 0; fcr = 0
        rtcHalf = 0L; rtcRd = 0
        vstat = 0
        ctsFlag = 0; ctsDone = 0L
        spi0T = 0L
        halted = false
        poweredOff = false
        micNext = 0L; micFlag = false
        thSnap = 0; thOk = false

        cpu.numregs = 16
        cpu.iso = 20
        cpu.vectorbase = 0xFFF0
        cpu.speedPercent = 84
        cpu.reset()
        cpu.cycles = savedCyc

        tlast = savedCyc
        touchInternal = savedTouch
        homePressed = savedHome
        nextVb = savedCyc + VB_CYC

        spu.reset()
        spuN = (savedCyc * 3L) / 2048L
        fbArgb.fill(0xFF000000.toInt())
    }

    override fun setTouchState(touchMask: Int) {
        // Convert UI bitmask (UL=1, UR=2, LL=4, LR=8) -> internal CTS pad bits (UL=1, UR=2, LR=4, LL=8)
        touchInternal = (touchMask and 3) or ((touchMask and 4) shl 1) or ((touchMask and 8) ushr 1)
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        // Home button: mapped to bit 0 (btnHome) or bit 1 (B fallback)
        val home = (btnMask and 3) != 0
        if (home && !homePressed && (io[0x86F].toInt() and 4) != 0) {
            io[0x8AB] = (io[0x8AB].toInt() or 0x400).toShort()
        }
        homePressed = home

        val end = nextVb
        lframe++
        fstart = cpu.cycles

        if (poweredOff) {
            cpu.cycles = end
            nextVb += VB_CYC
            if (cpu.cycles >= rtcNext()) rtcRun()
            fbArgb.fill(0xFF000000.toInt())
            if (homePressed || touchInternal != 0 || stayAwake ||
                ((rtc[0x40].toInt() and rtc[0x50].toInt() and 6) != 0)
            ) {
                powerOn()
            }
            System.arraycopy(fbArgb, 0, outPixels, 0, minOf(fbArgb.size, outPixels.size))
            resamplePcm()
            return ByteArray(0)
        }

        cpu.speedPercent = 84
        while (cpu.cycles < end) {
            spuRun()
            timersRun()
            tbRun()
            micRun()
            if (cpu.cycles >= rtcNext()) rtcRun()
            irqUpdate()

            if (halted) {
                if (cpu.sirq != 0) {
                    halted = false
                    continue
                }
                var t = timerNext()
                for (i in 0 until 3) {
                    if (tbnext[i] != 0L && (tbctl[i] and 0x6000) == 0x6000 && tbnext[i] < t) t = tbnext[i]
                }
                if (ctsDone != 0L && ctsDone < t) t = ctsDone
                if (micNext != 0L && micNext < t) t = micNext
                val rn = rtcNext()
                if (rn < t) t = rn
                val sn = spuNext()
                if (sn < t) t = sn
                if (t > end) t = end
                if (t <= cpu.cycles) t = cpu.cycles + 64L
                cpu.cycles = t
                continue
            }
            cpu.run(256)
        }
        nextVb += VB_CYC
        vblank()
        System.arraycopy(fbArgb, 0, outPixels, 0, minOf(fbArgb.size, outPixels.size))
        resamplePcm()
        return ByteArray(0)
    }

    private fun resamplePcm() {
        val step = ((70312.5 * 65536.0) / AUDIO_OUT_RATE.toDouble()).toLong()
        var nonZero = false
        for (i in 0 until AUDIO_SAMPLES_PER_FRAME) {
            var acc = 0
            var cnt = 0
            sndPos += step
            while (sndPos >= 65536L) {
                sndPos -= 65536L
                if (sndR != sndW) {
                    acc += snd[sndR].toInt()
                    sndR = (sndR + 1) and 8191
                }
                cnt++
            }
            val sample = if (cnt > 0) (acc / cnt).coerceIn(-32768, 32767) else 0
            if (sample != 0) nonZero = true
            pcmFrameOut[i] = sample.toShort()
        }
        while (((sndW - sndR) and 8191) > 4096) {
            sndR = (sndR + 1) and 8191
        }
        hasPcmReady = nonZero
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int>? {
        if (!hasPcmReady) return null
        hasPcmReady = false
        return pcmFrameOut.copyOf() to AUDIO_OUT_RATE
    }

    override fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {
        val localEpoch = localCalendarToEpoch(year, month, day, hour24, minute, second)
        setWall(localEpoch)
    }

    override fun setLinkPeer(peer: KotlinColorCore?) {
        val smartPeer = peer as? SmartColorCore
        linkPeer = smartPeer
        if (smartPeer != null) {
            lframe = 0L
            toneN = 0
        }
    }

    private fun sectUsed(i: Int): Boolean {
        val bitSet = ((dirty[i ushr 3].toInt() ushr (i and 7)) and 1) != 0
        return bitSet && (i + 1) * SECT <= flen
    }

    private fun sectBlank(i: Int): Boolean {
        val off = i * SECT
        for (k in 0 until SECT) {
            if (flash[off + k] != 0xFF.toByte()) return false
        }
        return true
    }

    override fun flushSave(savPath: String?): Boolean {
        if (savPath.isNullOrBlank()) return false
        if (!saveDirty && File(savPath).exists()) return true
        return runCatching {
            val out = ByteArrayOutputStream()
            val hdr = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            var count = 0
            for (i in 0 until NSECT) if (sectUsed(i)) count++
            hdr.put("SMSAVE01".toByteArray(Charsets.US_ASCII))
            hdr.putInt(count)
            hdr.putLong(rtcOff)
            out.write(hdr.array())
            val rtcCopy = rtc.copyOf()
            rtcCopy[0x40] = 0
            out.write(rtcCopy)
            val secBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until NSECT) {
                if (!sectUsed(i)) continue
                secBuf.clear()
                if (sectBlank(i)) {
                    secBuf.putInt(i or Int.MIN_VALUE)
                    out.write(secBuf.array())
                } else {
                    secBuf.putInt(i)
                    out.write(secBuf.array())
                    out.write(flash, i * SECT, SECT)
                }
            }
            val target = File(savPath)
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(out.toByteArray())
            tmp.renameTo(target)
            saveDirty = false
            true
        }.getOrDefault(false)
    }

    private fun loadSaveBytes(data: ByteArray): Boolean {
        if (data.size < 20 + 256) return false
        val magic = String(data, 0, 8, Charsets.US_ASCII)
        if (magic != "SMSAVE01") return false
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(8)
        val count = bb.int
        rtcOff = bb.long
        bb.get(rtc, 0, 256)
        rtcInit = true
        for (i in 0 until count) {
            if (bb.remaining() < 4) return false
            val raw = bb.int
            val blank = (raw and Int.MIN_VALUE) != 0
            val sec = raw and 0x7FFFFFFF
            if (!blank && bb.remaining() < SECT) return false
            if ((sec + 1) * SECT <= flen) {
                val off = sec * SECT
                if (blank) {
                    flash.fill(0xFF.toByte(), off, off + SECT)
                } else {
                    bb.get(flash, off, SECT)
                }
                dirty[sec ushr 3] = (dirty[sec ushr 3].toInt() or (1 shl (sec and 7))).toByte()
            } else if (!blank) {
                bb.position(bb.position() + SECT)
            }
        }
        saveDirty = false
        return true
    }

    override fun exportStateBytes(): ByteArray? = runCatching {
        val baos = ByteArrayOutputStream(65536)
        val out = DataOutputStream(baos)
        out.writeInt(STATE_MAGIC)
        out.writeInt(STATE_VERSION)
        for (v in ram) out.writeShort(v.toInt())
        for (v in io) out.writeShort(v.toInt())
        for (v in pal) out.writeShort(v.toInt())
        for (v in spr) out.writeShort(v.toInt())
        out.writeInt(bank)
        for (i in 0 until 8) { out.writeInt(tctl[i]); out.writeInt(tpre[i]); out.writeInt(tcnt[i]) }
        out.writeLong(tlast)
        for (i in 0 until 3) { out.writeInt(tbctl[i]); out.writeLong(tbnext[i]) }
        for (c in 0 until 2) {
            for (k in 0 until 8) out.writeInt(dmap[c][k])
            out.writeBoolean(dlat[c])
        }
        out.writeBoolean(tftKick); out.writeInt(dstat)
        out.write(fifo); out.writeInt(nfifo); out.writeInt(ftx); out.writeBoolean(fwel)
        out.writeInt(rxlatch); out.writeInt(faddr); out.writeInt(fcmd); out.writeInt(fstat); out.writeInt(fcr)
        out.write(rtc); out.writeLong(rtcOff); out.writeBoolean(rtcInit); out.writeLong(rtcHalf); out.writeInt(rtcRd)
        out.writeInt(vstat); out.writeLong(nextVb)
        out.writeInt(ctsFlag); out.writeLong(ctsDone)
        out.writeLong(spi0T); out.writeBoolean(halted); out.writeBoolean(poweredOff)
        out.writeLong(spuN)
        spu.writeState(out)
        cpu.writeState(out)
        out.write(dirty)
        var used = 0
        for (i in 0 until NSECT) if (sectUsed(i)) used++
        out.writeInt(used)
        for (i in 0 until NSECT) {
            if (!sectUsed(i)) continue
            out.writeInt(i)
            out.write(flash, i * SECT, SECT)
        }
        out.flush()
        baos.toByteArray()
    }.getOrNull()

    override fun importStateBytes(stateBytes: ByteArray): Boolean = runCatching {
        val inp = DataInputStream(ByteArrayInputStream(stateBytes))
        if (inp.readInt() != STATE_MAGIC) return false
        if (inp.readInt() != STATE_VERSION) return false
        for (i in ram.indices) ram[i] = inp.readShort()
        for (i in io.indices) io[i] = inp.readShort()
        for (i in pal.indices) pal[i] = inp.readShort()
        for (i in spr.indices) spr[i] = inp.readShort()
        bank = inp.readInt()
        for (i in 0 until 8) { tctl[i] = inp.readInt(); tpre[i] = inp.readInt(); tcnt[i] = inp.readInt() }
        tlast = inp.readLong()
        for (i in 0 until 3) { tbctl[i] = inp.readInt(); tbnext[i] = inp.readLong() }
        for (c in 0 until 2) {
            for (k in 0 until 8) dmap[c][k] = inp.readInt()
            dlat[c] = inp.readBoolean()
        }
        tftKick = inp.readBoolean(); dstat = inp.readInt()
        inp.readFully(fifo); nfifo = inp.readInt(); ftx = inp.readInt(); fwel = inp.readBoolean()
        rxlatch = inp.readInt(); faddr = inp.readInt(); fcmd = inp.readInt(); fstat = inp.readInt(); fcr = inp.readInt()
        inp.readFully(rtc); rtcOff = inp.readLong(); rtcInit = inp.readBoolean(); rtcHalf = inp.readLong(); rtcRd = inp.readInt()
        vstat = inp.readInt(); nextVb = inp.readLong()
        ctsFlag = inp.readInt(); ctsDone = inp.readLong()
        spi0T = inp.readLong(); halted = inp.readBoolean(); poweredOff = inp.readBoolean()
        spuN = inp.readLong()
        spu.readState(inp)
        cpu.readState(inp)
        inp.readFully(dirty)
        System.arraycopy(rom, 0, flash, 0, flen)
        val used = inp.readInt()
        for (k in 0 until used) {
            val sec = inp.readInt()
            if ((sec + 1) * SECT <= flen) {
                inp.readFully(flash, sec * SECT, SECT)
            } else {
                inp.skipBytes(SECT)
            }
        }
        wallCyc = cpu.cycles
        saveDirty = true
        true
    }.getOrDefault(false)
}
