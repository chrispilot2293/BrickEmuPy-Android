package com.brickemupy.android.cores.smart

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * GeneralPlus / Sunplus 16-channel SPU (OKI ADPCM + 8/16-bit PCM + hardware envelopes + beat IRQ)
 * ported faithfully from `tamagotchi-libretro/src/gpl_spu.c` (GPLv3).
 */
class GplSpu {
    companion object {
        private const val C_ENABLE = 0x00
        private const val C_MAINVOL = 0x01
        private const val C_FIQST = 0x03
        private const val C_BEATBASE = 0x04
        private const val C_BEAT = 0x05
        private const val C_ENVCLK0 = 0x06
        private const val C_ENVCLK0H = 0x07
        private const val C_ENVCLK1 = 0x08
        private const val C_ENVCLK1H = 0x09
        private const val C_RAMPDOWN = 0x0A
        private const val C_STOP = 0x0B
        private const val C_CONTROL = 0x0D
        private const val C_STATUS = 0x0F
        private const val C_REPEAT = 0x14
        private const val C_ENVMODE = 0x15
        private const val C_TONEREL = 0x16
        private const val C_ENVIRQ = 0x17

        private const val BIS = 0x4000
        private const val BIE = 0x8000

        private const val R_WADDR = 0x0
        private const val R_MODE = 0x1
        private const val R_LADDR = 0x2
        private const val R_PANVOL = 0x3
        private const val R_ENV0 = 0x4
        private const val R_ENVDATA = 0x5
        private const val R_ENV1 = 0x6
        private const val R_EADDRH = 0x7
        private const val R_EADDR = 0x8
        private const val R_WPREV = 0x9
        private const val R_ENVLOOP = 0xA
        private const val R_WDATA = 0xB
        private const val R_ADPCMSEL = 0xD

        private const val P_PHASEH = 0x0
        private const val P_RAMPCLK = 0x3
        private const val P_PHASE = 0x4

        private val ENVCLK_REGS = intArrayOf(C_ENVCLK0, C_ENVCLK0H, C_ENVCLK1, C_ENVCLK1H)
        private val ENVCLK_FRAMES = intArrayOf(4, 8, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 8192, 8192, 8192, 8192)
        private val RAMPDOWN_FRAMES = intArrayOf(13 * 4, 13 * 16, 13 * 64, 13 * 256, 13 * 1024, 13 * 4096, 65535, 65535)
        private val OKI_STEPS = intArrayOf(
            16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
            157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
            1060, 1166, 1282, 1411, 1552
        )
        private val OKI_IDX_SHIFT = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
    }

    val ctrl = IntArray(64)
    val ch = IntArray(256)
    val ph = IntArray(256)
    val envAddr = IntArray(16)
    val envclkFrame = IntArray(16)
    val rampdownFrame = IntArray(16)
    val adpcmSignal = IntArray(16)
    val adpcmStep = IntArray(16)
    val sampleShift = IntArray(16)
    val rateFx = IntArray(16)
    val rateAcc = IntArray(16)
    var beatBase: Int = 0
    var beatIrq: Boolean = false
    var fiq: Boolean = false

    fun reset() {
        ctrl.fill(0); ch.fill(0); ph.fill(0)
        envAddr.fill(0); envclkFrame.fill(0); rampdownFrame.fill(0)
        adpcmSignal.fill(0); adpcmStep.fill(0); sampleShift.fill(0)
        rateFx.fill(0); rateAcc.fill(0)
        beatBase = 0; beatIrq = false; fiq = false
        ctrl[C_REPEAT] = 0x3F
        ctrl[C_ENVMODE] = 0x3F
    }

    private fun chGet(c: Int, r: Int): Int = ch[(c shl 4) or r]
    private fun chSet(c: Int, r: Int, v: Int) { ch[(c shl 4) or r] = v and 0xFFFF }
    private fun phGet(c: Int, r: Int): Int = ph[(c shl 4) or r]

    private fun waveAddr(c: Int): Int = ((chGet(c, R_MODE) and 0x3F) shl 16) or chGet(c, R_WADDR)
    private fun loopAddr(c: Int): Int = (((chGet(c, R_MODE) ushr 6) and 0x3F) shl 16) or chGet(c, R_LADDR)
    private fun envAddrReg(c: Int): Int = ((chGet(c, R_EADDRH) and 0x3F) shl 16) or chGet(c, R_EADDR)
    private fun setWaveAddr(c: Int, a: Int) {
        chSet(c, R_WADDR, a and 0xFFFF)
        chSet(c, R_MODE, (chGet(c, R_MODE) and 0x3F.inv()) or ((a ushr 16) and 0x3F))
    }

    private fun toneMode(c: Int): Int = (chGet(c, R_MODE) ushr 12) and 3
    private fun isAdpcm(c: Int): Boolean = (chGet(c, R_MODE) and 0x8000) != 0
    private fun is16Bit(c: Int): Boolean = (chGet(c, R_MODE) and 0x4000) != 0
    private fun edd(c: Int): Int = chGet(c, R_ENVDATA) and 0x7F
    private fun setEdd(c: Int, v: Int) = chSet(c, R_ENVDATA, (chGet(c, R_ENVDATA) and 0x7F.inv()) or (v and 0x7F))
    private fun envCount(c: Int): Int = (chGet(c, R_ENVDATA) ushr 8) and 0xFF
    private fun setEnvCount(c: Int, v: Int) = chSet(c, R_ENVDATA, (chGet(c, R_ENVDATA) and 0xFF) or ((v and 0xFF) shl 8))
    private fun envLoad(c: Int): Int = chGet(c, R_ENV1) and 0xFF

    private fun updateRate(c: Int) {
        val phaseVal = ((phGet(c, P_PHASEH) and 7) shl 16) or phGet(c, P_PHASE)
        rateFx[c] = phaseVal ushr 1
        rateAcc[c] = 0
    }

    private fun envclkFrames(c: Int): Int {
        val regIdx = ENVCLK_REGS[c ushr 2]
        val v = (ctrl[regIdx] ushr ((c and 3) shl 2)) and 15
        return ENVCLK_FRAMES[v]
    }

    private fun rampdownFrames(c: Int): Int = RAMPDOWN_FRAMES[phGet(c, P_RAMPCLK) and 7]

    private fun okiClock(c: Int, nib: Int): Int {
        val step = OKI_STEPS[adpcmStep[c]]
        var diff = step ushr 3
        if ((nib and 1) != 0) diff += step ushr 2
        if ((nib and 2) != 0) diff += step ushr 1
        if ((nib and 4) != 0) diff += step
        if ((nib and 8) != 0) diff = -diff
        diff = (diff + adpcmSignal[c]).coerceIn(-2048, 2047)
        adpcmSignal[c] = diff
        adpcmStep[c] = (adpcmStep[c] + OKI_IDX_SHIFT[nib and 7]).coerceIn(0, 48)
        return diff
    }

    private fun startChannel(c: Int) {
        ctrl[C_STATUS] = ctrl[C_STATUS] or (1 shl c)
        envAddr[c] = envAddrReg(c)
        setEnvCount(c, envLoad(c))
        adpcmSignal[c] = 0
        adpcmStep[c] = 0
        sampleShift[c] = 0
        envclkFrame[c] = envclkFrames(c)
        rampdownFrame[c] = rampdownFrames(c)
    }

    private fun stopChannel(c: Int) {
        val m = 1 shl c
        ctrl[C_STATUS] = ctrl[C_STATUS] and m.inv()
        chSet(c, R_MODE, chGet(c, R_MODE) and 0x7FFF)
        ctrl[C_TONEREL] = ctrl[C_TONEREL] and m.inv()
        ctrl[C_RAMPDOWN] = ctrl[C_RAMPDOWN] and m.inv()
    }

    fun ctrlRead(off: Int): Int = ctrl[off and 0x3F]
    fun chRead(off: Int): Int = ch[off and 0xFF]
    fun phRead(off: Int): Int = ph[off and 0xFF]

    fun ctrlWrite(offIn: Int, vIn: Int) {
        val off = offIn and 0x3F
        val v = vIn and 0xFFFF
        when (off) {
            C_ENABLE -> {
                val changed = ctrl[off] xor v
                ctrl[off] = v
                for (c in 0 until 16) {
                    val m = 1 shl c
                    if ((changed and m) == 0) continue
                    if ((v and m) != 0) {
                        if ((ctrl[C_STOP] and m) == 0 && (ctrl[C_STATUS] and m) == 0) startChannel(c)
                    } else if ((ctrl[C_STATUS] and m) != 0) {
                        stopChannel(c)
                    }
                }
            }
            C_MAINVOL -> ctrl[off] = v and 0x7F
            C_FIQST -> {
                ctrl[off] = ctrl[off] and v.inv()
                fiq = ctrl[off] != 0
            }
            C_BEATBASE -> {
                ctrl[off] = v and 0x7FF
                beatBase = ctrl[off]
            }
            C_BEAT -> {
                ctrl[off] = ctrl[off] and (v and BIS).inv()
                ctrl[off] = (ctrl[off] and BIS) or (v and BIS.inv())
                beatIrq = (ctrl[off] and (BIS or BIE)) == (BIS or BIE)
            }
            C_RAMPDOWN -> {
                ctrl[off] = v and ctrl[C_STATUS]
                for (c in 0 until 16) {
                    if ((v and (1 shl c)) != 0) rampdownFrame[c] = rampdownFrames(c)
                }
            }
            C_STOP -> {
                val old = ctrl[off]
                ctrl[off] = ctrl[off] and v.inv()
                for (c in 0 until 16) {
                    val m = 1 shl c
                    if (((old xor ctrl[off]) and m) == 0) continue
                    if ((ctrl[C_ENABLE] and m) != 0 && (ctrl[C_STATUS] and m) == 0) startChannel(c)
                }
            }
            C_STATUS -> Unit
            C_ENVIRQ -> ctrl[off] = ctrl[off] and v.inv()
            else -> ctrl[off] = v
        }
    }

    fun chWrite(offIn: Int, vIn: Int) {
        val off = offIn and 0xFF
        val v = when (off and 15) {
            R_PANVOL -> vIn and 0x7F7F
            R_ENVDATA -> vIn and 0xFF7F
            R_ADPCMSEL -> vIn and 0xFE00
            else -> vIn and 0xFFFF
        }
        ch[off] = v
    }

    fun phWrite(offIn: Int, vIn: Int) {
        val off = offIn and 0xFF
        val v = vIn and 0xFFFF
        when (off and 15) {
            P_PHASEH -> { ph[off] = v and 7; updateRate(off ushr 4) }
            1, 2, P_RAMPCLK -> ph[off] = v and 7
            P_PHASE -> { ph[off] = v; updateRate(off ushr 4) }
            else -> ph[off] = v
        }
    }

    private fun loopChannel(c: Int) {
        setWaveAddr(c, loopAddr(c))
        sampleShift[c] = 0
    }

    private fun fetchSample(c: Int, rd: (Int) -> Int): Boolean {
        val tm = toneMode(c)
        chSet(c, R_WPREV, chGet(c, R_WDATA))
        var raw = if (tm != 0) rd(waveAddr(c)) and 0xFFFF else chGet(c, R_WDATA)
        if (isAdpcm(c)) {
            if (tm != 0 && raw == 0xFFFF) {
                if (tm == 1) { ctrl[C_STOP] = ctrl[C_STOP] or (1 shl c); stopChannel(c); return false }
                loopChannel(c)
                chSet(c, R_MODE, chGet(c, R_MODE) and 0x7FFF)
            } else {
                val sample = okiClock(c, (raw ushr sampleShift[c]) and 15)
                chSet(c, R_WDATA, (sample and 0xFFFF) xor 0x8000)
            }
        } else if (is16Bit(c)) {
            if (tm != 0 && raw == 0xFFFF) {
                if (tm == 1) { ctrl[C_STOP] = ctrl[C_STOP] or (1 shl c); stopChannel(c); return false }
                loopChannel(c)
            } else {
                chSet(c, R_WDATA, raw)
            }
        } else if (tm != 0) {
            raw = if (sampleShift[c] != 0) (raw and 0xFF00) else ((raw shl 8) and 0xFF00)
            raw = raw or (raw ushr 8)
            if (raw == 0xFFFF) {
                if (tm == 1) { ctrl[C_STOP] = ctrl[C_STOP] or (1 shl c); stopChannel(c); return false }
                loopChannel(c)
            } else {
                chSet(c, R_WDATA, raw)
            }
        }
        return true
    }

    private fun advanceChannel(c: Int, rd: (Int) -> Int): Boolean {
        rateAcc[c] += rateFx[c]
        var n = rateAcc[c] ushr 16
        rateAcc[c] = rateAcc[c] and 0xFFFF
        while (n-- > 0) {
            if (!fetchSample(c, rd)) return false
            if (isAdpcm(c)) {
                sampleShift[c] += 4
                if (sampleShift[c] >= 16) { sampleShift[c] = 0; setWaveAddr(c, waveAddr(c) + 1) }
            } else if (is16Bit(c)) {
                setWaveAddr(c, waveAddr(c) + 1)
            } else {
                sampleShift[c] += 8
                if (sampleShift[c] >= 16) { sampleShift[c] = 0; setWaveAddr(c, waveAddr(c) + 1) }
            }
        }
        return true
    }

    private fun rampdownTick(c: Int) {
        val old = edd(c)
        val off = (chGet(c, R_ENVLOOP) ushr 9) and 0x7F
        val n = if (old >= off) old - off else 0
        if (n > 0) {
            setEdd(c, n)
            rampdownFrame[c] = rampdownFrames(c)
        } else {
            ctrl[C_STOP] = ctrl[C_STOP] or (1 shl c)
            stopChannel(c)
        }
    }

    private fun envelopeTick(c: Int, rd: (Int) -> Int) {
        var count = envCount(c)
        val cur = edd(c)
        if (count > 0) setEnvCount(c, --count)
        if (count == 0) {
            val e0 = chGet(c, R_ENV0)
            val target = (e0 ushr 8) and 0x7F
            val inc = e0 and 0x7F
            var n = cur
            if (n != target) {
                if ((e0 and 0x80) != 0) {
                    n = if (cur >= inc) cur - inc else 0
                    if (n < target) n = target
                    if (n == 0) {
                        ctrl[C_STOP] = ctrl[C_STOP] or (1 shl c)
                        stopChannel(c)
                        return
                    }
                } else {
                    n = cur + inc
                    if (n >= target) n = target
                }
            }
            if (n == target) {
                val e1 = chGet(c, R_ENV1)
                if ((e1 and 0x100) != 0) {
                    val rc = ((e1 ushr 9) and 0x7F) - 1
                    if (rc <= 0) {
                        chSet(c, R_ENV0, rd(envAddr[c]))
                        chSet(c, R_ENV1, rd(envAddr[c] + 1))
                        chSet(c, R_ENVLOOP, rd(envAddr[c] + 2))
                        envAddr[c] = envAddrReg(c) + (chGet(c, R_ENVLOOP) and 0x1FF)
                    } else {
                        chSet(c, R_ENV1, (e1 and 0x1FF) or ((rc and 0x7F) shl 9))
                    }
                } else {
                    chSet(c, R_ENV0, rd(envAddr[c]))
                    chSet(c, R_ENV1, rd(envAddr[c] + 1))
                    envAddr[c] += 2
                }
            }
            setEnvCount(c, envLoad(c))
            setEdd(c, n)
        }
    }

    fun tick(rd: (Int) -> Int): Short {
        if (beatBase > 0) beatBase--
        if (beatBase == 0) {
            beatBase = ctrl[C_BEATBASE]
            var bc = ctrl[C_BEAT] and 0x3FFF
            if (bc > 0) {
                bc--
                ctrl[C_BEAT] = (ctrl[C_BEAT] and 0x3FFF.inv()) or bc
            }
            if (bc == 0 && (ctrl[C_BEAT] and BIE) != 0) {
                ctrl[C_BEAT] = ctrl[C_BEAT] or BIS
                beatIrq = true
            }
        }
        val status = ctrl[C_STATUS]
        if (status == 0) return 0

        var left = 0
        var right = 0
        val noInterp = (ctrl[C_CONTROL] and 0x0200) != 0
        for (c in 0 until 16) {
            val m = 1 shl c
            if ((status and m) == 0) continue
            if (!advanceChannel(c, rd)) continue
            var smp = ((chGet(c, R_WDATA) xor 0x8000).toShort()).toInt()
            if (!noInterp) {
                val prev = ((chGet(c, R_WPREV) xor 0x8000).toShort()).toInt()
                val f = rateAcc[c] ushr 8
                smp = ((prev * (0x100 - f)) shr 8) + ((smp * f) shr 8)
            }
            smp = (smp * edd(c)) shr 7
            val pv = chGet(c, R_PANVOL)
            val vol = pv and 0x7F
            val pan = (pv ushr 8) and 0x7F
            val pl: Int
            val pr: Int
            if (pan < 0x40) {
                pl = 0x7F * vol; pr = pan * 2 * vol
            } else {
                pl = (0x7F - pan) * 2 * vol; pr = 0x7F * vol
            }
            left += (smp * pl) shr 14
            right += (smp * pr) shr 14

            if ((ctrl[C_RAMPDOWN] and m) != 0) {
                if (rampdownFrame[c] > 0) rampdownFrame[c]--
                if (rampdownFrame[c] == 0) rampdownTick(c)
            } else if ((ctrl[C_ENVMODE] and m) == 0) {
                if (envclkFrame[c] > 0) envclkFrame[c]--
                if (envclkFrame[c] == 0) {
                    envelopeTick(c, rd)
                    envclkFrame[c] = envclkFrames(c)
                }
            }
        }
        if (((ctrl[C_CONTROL] ushr 6) and 3) == 0) {
            left = left shr 4; right = right shr 4
        } else {
            left = left shr 2; right = right shr 2
        }
        val mv = ctrl[C_MAINVOL]
        left = (left * mv) shr 7
        right = (right * mv) shr 7
        val mono = ((left + right) / 2).coerceIn(-32768, 32767)
        return mono.toShort()
    }

    fun writeState(out: DataOutputStream) {
        for (v in ctrl) out.writeInt(v)
        for (v in ch) out.writeInt(v)
        for (v in ph) out.writeInt(v)
        for (v in envAddr) out.writeInt(v)
        for (v in envclkFrame) out.writeInt(v)
        for (v in rampdownFrame) out.writeInt(v)
        for (v in adpcmSignal) out.writeInt(v)
        for (v in adpcmStep) out.writeInt(v)
        for (v in sampleShift) out.writeInt(v)
        for (v in rateFx) out.writeInt(v)
        for (v in rateAcc) out.writeInt(v)
        out.writeInt(beatBase); out.writeBoolean(beatIrq); out.writeBoolean(fiq)
    }

    fun readState(inp: DataInputStream) {
        for (i in ctrl.indices) ctrl[i] = inp.readInt()
        for (i in ch.indices) ch[i] = inp.readInt()
        for (i in ph.indices) ph[i] = inp.readInt()
        for (i in envAddr.indices) envAddr[i] = inp.readInt()
        for (i in envclkFrame.indices) envclkFrame[i] = inp.readInt()
        for (i in rampdownFrame.indices) rampdownFrame[i] = inp.readInt()
        for (i in adpcmSignal.indices) adpcmSignal[i] = inp.readInt()
        for (i in adpcmStep.indices) adpcmStep[i] = inp.readInt()
        for (i in sampleShift.indices) sampleShift[i] = inp.readInt()
        for (i in rateFx.indices) rateFx[i] = inp.readInt()
        for (i in rateAcc.indices) rateAcc[i] = inp.readInt()
        beatBase = inp.readInt(); beatIrq = inp.readBoolean(); fiq = inp.readBoolean()
    }
}
