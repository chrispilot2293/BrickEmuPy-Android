package com.brickemupy.android.cores.smart

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * SunPlus / GeneralPlus u'nSP (ISA 2.0) 16-bit CPU interpreter in pure Kotlin (ART).
 *
 * Ported faithfully from `tamagotchi-libretro/src/unsp.c` (GPLv3, originally from MAME's
 * u'nSP core by Segher Boessenkool, Ryan Holtz, and David Haywood).
 * Zero per-instruction heap allocations.
 */
class UnspCpu(
    private val busRead: (Int) -> Int,
    private val busWrite: (Int, Int) -> Unit,
    private val vecRead: ((Int) -> Int)? = null
) {
    companion object {
        const val REG_SP = 0
        const val REG_R1 = 1
        const val REG_R2 = 2
        const val REG_R3 = 3
        const val REG_R4 = 4
        const val REG_BP = 5
        const val REG_SR = 6
        const val REG_PC = 7

        const val UNSP_N = 0x0200
        const val UNSP_Z = 0x0100
        const val UNSP_S = 0x0080
        const val UNSP_C = 0x0040
        const val UNSP_N_SHIFT = 9
        const val UNSP_S_SHIFT = 7

        const val FIQ_LINE = 0
        const val IRQ0_LINE = 1
        const val IRQ1_LINE = 2
        const val IRQ2_LINE = 3
        const val IRQ3_LINE = 4
        const val IRQ4_LINE = 5
        const val IRQ5_LINE = 6
        const val IRQ6_LINE = 7
        const val IRQ7_LINE = 8
    }

    val r = IntArray(16)
    val secbank = IntArray(4)

    var enableIrq: Int = 0
    var enableFiq: Int = 0
    var irq: Int = 0
    var fiq: Int = 0
    var firMove: Int = 1
    var sb: Int = 0
    var aq: Int = 0
    var fra: Int = 0
    var bnk: Int = 0
    var ine: Int = 0
    var pri: Int = 8
    var sirq: Int = 0
    var icount: Int = 0
    var cycles: Long = 0L
    var badOp: Int = 0

    var iso: Int = 20
    var numregs: Int = 16
    var vectorbase: Int = 0xFFF0
    var speedPercent: Int = 84

    // Scratch buffer for MULS (max size 16) — zero allocations
    private val mulsValues = IntArray(16)

    // Reusable output fields for doBasicAluOps (avoids IntArray/Pair allocations)
    private var aluLres: Int = 0

    fun lpc(): Int = ((r[REG_SR] and 0x3F) shl 16) or (r[REG_PC] and 0xFFFF)

    private fun lregI(reg: Int): Int = ((r[REG_SR] shl 6) and 0x3F0000) or (r[reg] and 0xFFFF)

    private fun read16(addr: Int): Int = busRead(addr and 0x3FFFFF) and 0xFFFF

    private fun write16(addr: Int, value: Int) {
        busWrite(addr and 0x3FFFFF, value and 0xFFFF)
    }

    private fun addLpc(offset: Int) {
        val newLpc = (lpc() + offset) and 0x3FFFFF
        r[REG_PC] = newLpc and 0xFFFF
        r[REG_SR] = (r[REG_SR] and 0xFFC0) or ((newLpc ushr 16) and 0x3F)
    }

    private fun bit(x: Int, n: Int): Int = (x ushr n) and 1

    private fun countlOne16(v: Int): Int {
        var n = 0
        while (n < 16 && (v and (0x8000 ushr n)) != 0) n++
        return n
    }

    private fun countlZero16(v: Int): Int {
        var n = 0
        while (n < 16 && (v and (0x8000 ushr n)) == 0) n++
        return n
    }

    private fun getDs(): Int = (r[REG_SR] ushr 10) and 0x3F

    private fun setDs(ds: Int) {
        r[REG_SR] = (r[REG_SR] and 0x03FF) or ((ds and 0x3F) shl 10)
    }

    private fun swapSecbank() {
        var t = r[REG_R1]; r[REG_R1] = secbank[0]; secbank[0] = t
        t = r[REG_R2]; r[REG_R2] = secbank[1]; secbank[1] = t
        t = r[REG_R3]; r[REG_R3] = secbank[2]; secbank[2] = t
        t = r[REG_R4]; r[REG_R4] = secbank[3]; secbank[3] = t
    }

    private fun setFr(fr: Int) {
        aq = bit(fr, 14)
        val oldBank = bnk
        bnk = bit(fr, 13)
        if (bnk != oldBank) swapSecbank()
        fra = bit(fr, 12)
        firMove = bit(fr, 11)
        sb = (fr ushr 7) and 0xF
        enableFiq = bit(fr, 6)
        enableIrq = bit(fr, 5)
        ine = bit(fr, 4)
        pri = fr and 0xF
    }

    private fun getFr(): Int {
        return (aq shl 14) or
            (bnk shl 13) or
            (fra shl 12) or
            (firMove shl 11) or
            (sb shl 7) or
            (enableFiq shl 6) or
            (enableIrq shl 5) or
            (ine shl 4) or
            (pri and 0xF)
    }

    private fun updateNzsc(value: Int, r0: Int, r1: Int) {
        var sr = r[REG_SR] and (UNSP_N or UNSP_Z or UNSP_S or UNSP_C).inv()
        if (bit(value, 16) != bit(r0 xor r1, 15)) sr = sr or UNSP_S
        if (bit(value, 15) != 0) sr = sr or UNSP_N
        if ((value and 0xFFFF) == 0) sr = sr or UNSP_Z
        if (bit(value, 16) != 0) sr = sr or UNSP_C
        r[REG_SR] = sr
    }

    private fun updateNz(value: Int) {
        var sr = r[REG_SR] and (UNSP_N or UNSP_Z).inv()
        if ((value and 0x8000) != 0) sr = sr or UNSP_N
        if ((value and 0xFFFF) == 0) sr = sr or UNSP_Z
        r[REG_SR] = sr
    }

    private fun pushReg(value: Int, regIdx: Int) {
        write16(r[regIdx], value)
        r[regIdx] = (r[regIdx] - 1) and 0xFFFF
    }

    private fun popReg(regIdx: Int): Int {
        r[regIdx] = (r[regIdx] + 1) and 0xFFFF
        return read16(r[regIdx])
    }

    private fun fetchVector(n: Int): Int {
        val vr = vecRead
        return if (vr != null) vr(n) and 0xFFFF else read16(vectorbase + n)
    }

    fun reset() {
        for (i in 0 until 16) r[i] = if (i < numregs) 0 else 0xBEEF
        secbank.fill(0)
        r[REG_PC] = fetchVector(0x07)
        enableIrq = 0
        enableFiq = 0
        firMove = 1
        sb = 0
        aq = 0
        fra = 0
        bnk = 0
        ine = 0
        pri = 8
        fiq = 0
        irq = 0
        sirq = 0
        badOp = 0
    }

    fun setIrq(line: Int, state: Boolean) {
        val mask = 1 shl line
        sirq = if (state) (sirq or mask) else (sirq and mask.inv())
    }

    private fun triggerFiq() {
        if (enableFiq == 0 || fiq != 0) return
        fiq = 1
        pushReg(r[REG_PC], REG_SP)
        pushReg(r[REG_SR], REG_SP)
        if (ine != 0) pushReg(getFr(), REG_SP)
        r[REG_PC] = fetchVector(0x06)
        r[REG_SR] = 0
    }

    private fun triggerIrq(line: Int) {
        if (fiq != 0 || (ine == 0 && irq == 1) || pri <= line || enableIrq == 0) return
        irq = 1
        pushReg(r[REG_PC], REG_SP)
        pushReg(r[REG_SR], REG_SP)
        if (ine != 0) {
            pushReg(getFr(), REG_SP)
            pri = line
        }
        r[REG_PC] = fetchVector(0x08 + line)
        r[REG_SR] = 0
    }

    private fun checkIrqs() {
        val s = sirq
        if (s == 0) return
        var highest = -1
        for (i in 0..8) {
            if (((s ushr i) and 1) != 0) {
                highest = i
                break
            }
        }
        if (highest == FIQ_LINE) {
            if (enableFiq != 0 && fiq == 0) {
                triggerFiq()
                return
            }
            highest = -1
            for (i in 1..8) {
                if (((s ushr i) and 1) != 0) {
                    highest = i
                    break
                }
            }
            if (highest < 0) return
        }
        triggerIrq(highest - 1)
    }

    fun run(cyclesToRun: Int): Int {
        val base = cycles
        val sp = if (speedPercent > 0) speedPercent else 100
        val budget = (cyclesToRun * sp) / 100
        icount = budget
        while (icount >= 0) {
            val op = read16(lpc())
            addLpc(1)
            executeOne(op)
            cycles = base + ((budget - icount).toLong() * 100L) / sp.toLong()
            if (op != 0x9A98) checkIrqs()
        }
        return (cycles - base).toInt()
    }

    private fun executeOne(op: Int) {
        val op0 = (op ushr 12) and 15
        val opa = (op ushr 9) and 7
        val op1 = (op ushr 6) and 7

        if (op0 == 0xF) {
            executeFxxxGroup(op)
            return
        }
        if (op0 < 0xF && opa == 0x7 && op1 < 2) {
            executeJumps(op)
            return
        }
        if (op0 == 0xE) {
            executeExxxGroup(op)
            return
        }
        executeRemaining(op)
    }

    private fun doBasicAluOps(op0: Int, r0: Int, r1: Int, r2: Int, updateFlags: Boolean): Boolean {
        when (op0) {
            0x00 -> { // Add
                aluLres = r0 + r1
                if (updateFlags) updateNzsc(aluLres, r0, r1)
            }
            0x01 -> { // Add w/ carry
                val c = if ((r[REG_SR] and UNSP_C) != 0) 1 else 0
                aluLres = r0 + r1 + c
                if (updateFlags) updateNzsc(aluLres, r0, r1)
            }
            0x02 -> { // Subtract
                val inv1 = r1.inv() and 0xFFFF
                aluLres = r0 + inv1 + 1
                if (updateFlags) updateNzsc(aluLres, r0, inv1)
            }
            0x03 -> { // Subtract w/ carry
                val c = if ((r[REG_SR] and UNSP_C) != 0) 1 else 0
                val inv1 = r1.inv() and 0xFFFF
                aluLres = r0 + inv1 + c
                if (updateFlags) updateNzsc(aluLres, r0, inv1)
            }
            0x04 -> { // Compare
                val inv1 = r1.inv() and 0xFFFF
                aluLres = r0 + inv1 + 1
                if (updateFlags) updateNzsc(aluLres, r0, inv1)
                return false
            }
            0x06 -> { // Negate
                aluLres = (-r1) and 0xFFFF
                if (updateFlags) updateNz(aluLres)
            }
            0x08 -> { // XOR
                aluLres = r0 xor r1
                if (updateFlags) updateNz(aluLres)
            }
            0x09 -> { // Load
                aluLres = r1
                if (updateFlags) updateNz(aluLres)
            }
            0x0A -> { // OR
                aluLres = r0 or r1
                if (updateFlags) updateNz(aluLres)
            }
            0x0B -> { // AND
                aluLres = r0 and r1
                if (updateFlags) updateNz(aluLres)
            }
            0x0C -> { // Test
                aluLres = r0 and r1
                if (updateFlags) updateNz(aluLres)
                return false
            }
            0x0D -> { // Store
                write16(r2, r0)
                return false
            }
            else -> return false
        }
        return true
    }

    private fun executeRemaining(op: Int) {
        val op0 = (op ushr 12) and 15
        val opa = (op ushr 9) and 7
        val op1 = (op ushr 6) and 7
        val opn = (op ushr 3) and 7
        val opb = op and 7
        val lowerOp = (op1 shl 4) or op0

        if (lowerOp == 0x2D) { // Push
            var cnt = opn
            var idx = opa
            icount -= 4 + 2 * cnt
            while (cnt-- > 0) {
                pushReg(r[idx and 7], opb)
                idx--
            }
            return
        } else if (lowerOp == 0x29) {
            if (op == 0x9A98) { // RETI
                icount -= 8
                if (ine != 0) setFr(popReg(REG_SP))
                r[REG_SR] = popReg(REG_SP)
                r[REG_PC] = popReg(REG_SP)
                if (fiq != 0) fiq = 0
                else if (irq != 0) irq = 0
                return
            } else { // Pop
                var cnt = opn
                var idx = opa
                icount -= 4 + 2 * cnt
                while (cnt-- > 0) {
                    idx++
                    r[idx and 7] = popReg(opb)
                }
                return
            }
        }

        var r0 = r[opa]
        var r1 = 0
        var r2 = 0

        when (op1) {
            0x00 -> { // r, [bp+imm6]
                icount -= 6
                r2 = (r[REG_BP] + (op and 0x3F)) and 0xFFFF
                if (op0 != 0x0D) r1 = read16(r2)
            }
            0x01 -> { // r, imm6
                icount -= 2
                r1 = op and 0x3F
            }
            0x03 -> { // Indirect
                icount -= if (opa == 7) 7 else 6
                val lsbits = opn and 3
                if ((opn and 4) != 0) {
                    when (lsbits) {
                        0 -> {
                            r2 = lregI(opb)
                            if (op0 != 0x0D) r1 = read16(r2)
                        }
                        1 -> {
                            r2 = lregI(opb)
                            if (op0 != 0x0D) r1 = read16(r2)
                            r[opb] = (r[opb] - 1) and 0xFFFF
                            if (r[opb] == 0xFFFF) r[REG_SR] = (r[REG_SR] - 0x0400) and 0xFFFF
                        }
                        2 -> {
                            r2 = lregI(opb)
                            if (op0 != 0x0D) r1 = read16(r2)
                            r[opb] = (r[opb] + 1) and 0xFFFF
                            if (r[opb] == 0x0000) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                        }
                        3 -> {
                            r[opb] = (r[opb] + 1) and 0xFFFF
                            if (r[opb] == 0x0000) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                            r2 = lregI(opb)
                            if (op0 != 0x0D) r1 = read16(r2)
                        }
                    }
                } else {
                    when (lsbits) {
                        0 -> {
                            r2 = r[opb]
                            if (op0 != 0x0D) r1 = read16(r2)
                        }
                        1 -> {
                            r2 = r[opb]
                            if (op0 != 0x0D) r1 = read16(r2)
                            r[opb] = (r[opb] - 1) and 0xFFFF
                        }
                        2 -> {
                            r2 = r[opb]
                            if (op0 != 0x0D) r1 = read16(r2)
                            r[opb] = (r[opb] + 1) and 0xFFFF
                        }
                        3 -> {
                            r[opb] = (r[opb] + 1) and 0xFFFF
                            r2 = r[opb]
                            if (op0 != 0x0D) r1 = read16(r2)
                        }
                    }
                }
            }
            0x04 -> {
                when (opn) {
                    0x00 -> {
                        icount -= if (opa == 7) 5 else 3
                        r1 = r[opb]
                    }
                    0x01 -> {
                        icount -= if (opa == 7) 5 else 4
                        r0 = r[opb]
                        r1 = read16(lpc())
                        addLpc(1)
                    }
                    0x02 -> {
                        icount -= if (opa == 7) 8 else 7
                        r0 = r[opb]
                        r2 = read16(lpc())
                        addLpc(1)
                        if (op0 != 0x0D) r1 = read16(r2)
                    }
                    0x03 -> {
                        icount -= if (opa == 7) 8 else 7
                        r1 = r0
                        r0 = r[opb]
                        r2 = read16(lpc())
                        addLpc(1)
                    }
                    else -> {
                        icount -= if (opa == 7) 5 else 3
                        var shift = (r[opb] shl 4) or sb
                        if ((shift and 0x80000) != 0) shift = shift or 0xF00000
                        shift = shift ushr (opn - 3)
                        sb = shift and 0x0F
                        r1 = (shift ushr 4) and 0xFFFF
                    }
                }
            }
            0x05 -> {
                icount -= if (opa == 7) 5 else 3
                if ((opn and 4) != 0) {
                    val shift = ((r[opb] shl 4) or sb) ushr (opn - 3)
                    sb = shift and 0x0F
                    r1 = (shift ushr 4) and 0xFFFF
                } else {
                    val shift = ((sb shl 16) or r[opb]) shl (opn + 1)
                    sb = (shift ushr 16) and 0x0F
                    r1 = shift and 0xFFFF
                }
            }
            0x06 -> {
                icount -= if (opa == 7) 5 else 3
                var shift = (((sb shl 16) or r[opb]) shl 4) or sb
                if ((opn and 4) != 0) {
                    shift = shift ushr (opn - 3)
                    sb = shift and 0x0F
                } else {
                    shift = shift shl (opn + 1)
                    sb = (shift ushr 20) and 0x0F
                }
                r1 = (shift ushr 4) and 0xFFFF
            }
            0x07 -> {
                icount -= if (opa == 7) 6 else 5
                r2 = op and 0x3F
                r1 = read16(r2)
            }
        }

        if (doBasicAluOps(op0, r0, r1, r2, opa != 7)) {
            if (op1 == 0x04 && opn == 0x03) {
                write16(r2, aluLres)
            } else {
                r[opa] = aluLres and 0xFFFF
            }
        }
    }

    private fun executeJumps(op: Int) {
        val op0 = (op ushr 12) and 15
        val op1 = (op ushr 6) and 7
        val opimm = op and 0x3F
        val sr = r[REG_SR]
        val take = when (op0) {
            0 -> (sr and UNSP_C) == 0
            1 -> (sr and UNSP_C) != 0
            2 -> (sr and UNSP_S) == 0
            3 -> (sr and UNSP_S) != 0
            4 -> (sr and UNSP_Z) == 0
            5 -> (sr and UNSP_Z) != 0
            6 -> (sr and UNSP_N) == 0
            7 -> (sr and UNSP_N) != 0
            8 -> (sr and (UNSP_Z or UNSP_C)) != UNSP_C
            9 -> (sr and (UNSP_Z or UNSP_C)) == UNSP_C
            10 -> (sr and (UNSP_Z or UNSP_S)) != 0
            11 -> (sr and (UNSP_Z or UNSP_S)) == 0
            12 -> ((sr and UNSP_N) ushr UNSP_N_SHIFT) == ((sr and UNSP_S) ushr UNSP_S_SHIFT)
            13 -> ((sr and UNSP_N) ushr UNSP_N_SHIFT) != ((sr and UNSP_S) ushr UNSP_S_SHIFT)
            14 -> true
            else -> {
                badOp++
                return
            }
        }
        if (take) {
            icount -= 4
            addLpc(if (op1 == 0) opimm else -opimm)
        } else {
            icount -= 2
        }
    }

    private fun executeExxxGroup(op: Int) {
        if ((op and 0xF1C8) == 0xE000) {
            val bitop = (op and 0x0030) ushr 4
            val rd = (op and 0x0E00) ushr 9
            val rs = op and 0x0007
            val offset = r[rs] and 0xF
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(r[rd], offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> r[rd] = r[rd] or (1 shl offset)
                2 -> r[rd] = r[rd] and (1 shl offset).inv()
                3 -> r[rd] = r[rd] xor (1 shl offset)
            }
            return
        }
        if ((op and 0xF1C0) == 0xE040) {
            val bitop = (op and 0x0030) ushr 4
            val rd = (op and 0x0E00) ushr 9
            val offset = op and 0x000F
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(r[rd], offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> r[rd] = r[rd] or (1 shl offset)
                2 -> r[rd] = r[rd] and (1 shl offset).inv()
                3 -> r[rd] = r[rd] xor (1 shl offset)
            }
            return
        }
        if ((op and 0xF1C0) == 0xE180 || (op and 0xF1C0) == 0xE1C0 ||
            (op and 0xF1C8) == 0xE100 || (op and 0xF1C8) == 0xE140
        ) {
            val bitop = (op and 0x0030) ushr 4
            val rd = (op and 0x0E00) ushr 9
            val useImm = (op and 0x0080) != 0
            val useDs = (op and 0x0040) != 0
            val offset = if (useImm) (op and 0xF) else (r[op and 7] and 0xF)
            val addr = if (useDs) (r[rd] or (getDs() shl 16)) else r[rd]
            val orig = read16(addr)
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(orig, offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> write16(addr, orig or (1 shl offset))
                2 -> write16(addr, orig and (1 shl offset).inv())
                3 -> write16(addr, orig xor (1 shl offset))
            }
            return
        }
        if ((op and 0xF1F8) == 0xE008) {
            val opa = (op ushr 9) and 7
            val opb = op and 7
            icount -= 12
            val lres = r[opa].toLong() * r[opb].toLong()
            r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
            r[REG_R3] = (lres and 0xFFFFL).toInt()
            return
        }
        if ((op and 0xF180) == 0xE080) {
            badOp++
            return
        }
        if ((op and 0xF188) == 0xE108) {
            val rd = (op and 0x0E00) ushr 9
            val shiftOp = (op and 0x0070) ushr 4
            val rs = op and 0x0007
            val sh = r[rs] and 0x1F
            when (shiftOp) {
                0 -> r[rd] = (r[rd].toShort().toInt() shr sh) and 0xFFFF
                1 -> {
                    val res = (r[rd] shl 16) shr sh
                    r[REG_R3] = (r[REG_R3] or (res and 0xFFFF)) and 0xFFFF
                    r[REG_R4] = (res ushr 16) and 0xFFFF
                }
                2 -> r[rd] = (r[rd] shl sh) and 0xFFFF
                3 -> {
                    val res = r[rd].toLong() shl sh
                    r[REG_R3] = (res and 0xFFFFL).toInt()
                    r[REG_R4] = (r[REG_R4] or ((res ushr 16) and 0xFFFFL).toInt()) and 0xFFFF
                }
                4 -> r[rd] = (r[rd] ushr sh) and 0xFFFF
                5 -> {
                    val res = (r[rd].toLong() shl 16) ushr sh
                    r[REG_R3] = (r[REG_R3] or (res and 0xFFFFL).toInt()) and 0xFFFF
                    r[REG_R4] = ((res ushr 16) and 0xFFFFL).toInt()
                }
                else -> badOp++
            }
            return
        }
        badOp++
    }

    private fun executeFxxx000Group(op: Int) {
        if (iso >= 12) {
            if ((op and 0xFFC0) == 0xFE00) { setDs(op and 0x3F); return }
            if ((op and 0xF1F8) == 0xF020) { r[op and 7] = getDs(); return }
            if ((op and 0xF1F8) == 0xF028) { setDs(r[op and 7]); return }
            if ((op and 0xF1F8) == 0xF030) { r[op and 7] = getFr(); return }
            if ((op and 0xF1F8) == 0xF038) { setFr(r[op and 7]); return }
        }
        val opa = (op ushr 9) and 7
        val opb = op and 7
        icount -= 12
        var lres = r[opa].toLong() * r[opb].toLong()
        if ((r[opb] and 0x8000) != 0) lres -= r[opa].toLong() shl 16
        r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
        r[REG_R3] = (lres and 0xFFFFL).toInt()
    }

    private fun executeFxxx001Group(op: Int) {
        if ((op and 0xF3C0) == 0xF040) {
            icount -= 9
            val r1 = read16(lpc())
            addLpc(1)
            pushReg(r[REG_PC], REG_SP)
            pushReg(r[REG_SR], REG_SP)
            r[REG_PC] = r1
            r[REG_SR] = (r[REG_SR] and 0xFFC0) or (op and 0x3F)
            return
        }
        if ((op and 0xF3C0) == 0xF240 && iso >= 20) {
            val bitop = (op and 0x0030) ushr 4
            val offset = op and 0x000F
            val d = (op and 0x0400) ushr 10
            val imm16 = read16(lpc())
            addLpc(1)
            val addr = if (d != 0) (imm16 or (getDs() shl 16)) else imm16
            val orig = read16(addr)
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(orig, offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> write16(addr, orig or (1 shl offset))
                2 -> write16(addr, orig and (1 shl offset).inv())
                3 -> write16(addr, orig xor (1 shl offset))
            }
            return
        }
        badOp++
    }

    private fun executeFxxx010Group(op: Int) {
        if ((op and 0xFFC0) == 0xFE80) {
            icount -= 5
            r[REG_PC] = read16(lpc())
            r[REG_SR] = (r[REG_SR] and 0xFFC0) or (op and 0x3F)
            return
        }
        val rawSize = (op ushr 3) and 7
        val size = if (rawSize != 0) rawSize else 16
        executeMuls((op ushr 9) and 7, op and 7, size, rdSigned = false)
    }

    private fun executeFxxx011Group(op: Int) {
        if ((op and 0xFFC0) == 0xFEC0 && iso >= 12) {
            icount -= 5
            r[REG_PC] = r[REG_R3]
            r[REG_SR] = (r[REG_SR] and 0xFFC0) or (r[REG_R4] and 0x3F)
            return
        }
        executeMuls((op ushr 9) and 7, op and 7, ((op ushr 3) and 7) + 8, rdSigned = false)
    }

    private fun executeFxxx100Group(op: Int) {
        if ((op and 0xF1F8) == 0xF108) {
            val opa = (op ushr 9) and 7
            val opb = op and 7
            icount -= 12
            val lres = r[opa].toShort().toLong() * r[opb].toShort().toLong()
            r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
            r[REG_R3] = (lres and 0xFFFFL).toInt()
            return
        }
        badOp++
    }

    private fun executeDivq() {
        var p = if (aq != 0) (r[REG_R4] and 0xFFFF) - 0x10000 else (r[REG_R4] and 0xFFFF)
        var q = r[REG_R3] and 0xFFFF
        val d = r[REG_R2] and 0xFFFF
        p = p * 2 + (q ushr 15)
        q = (q shl 1) and 0xFFFF
        p = if (aq != 0) p + d else p - d
        aq = if (p < 0) 1 else 0
        if (aq == 0) q = q or 1
        r[REG_R4] = p and 0xFFFF
        r[REG_R3] = q
    }

    private fun executeFxxx101Group(op: Int) {
        icount -= 1
        val low = op and 0x01FF
        when (low) {
            0x146 -> { fra = 0; return }
            0x147 -> { fra = 1; return }
            0x14A -> { if (bnk != 0) swapSecbank(); bnk = 0; return }
            0x14B -> { if (bnk == 0) swapSecbank(); bnk = 1; return }
            0x14D -> { ine = 0; return }
            0x14F -> { ine = 1; return }
            0x144 -> { firMove = 1; return }
            0x145 -> { firMove = 0; return }
            0x161, 0x169, 0x171, 0x179 -> {
                val addr = r[REG_R3] or ((r[REG_R4] and 0x3F) shl 16)
                pushReg(r[REG_PC], REG_SP)
                pushReg(r[REG_SR], REG_SP)
                r[REG_PC] = addr and 0xFFFF
                r[REG_SR] = (r[REG_SR] and 0xFFC0) or ((addr ushr 16) and 0x3F)
                return
            }
            0x162, 0x16A, 0x172, 0x17A -> { badOp++; return }
            0x163, 0x16B, 0x173, 0x17B -> { executeDivq(); return }
            0x164, 0x16C, 0x174, 0x17C -> {
                val r4 = r[REG_R4]
                r[REG_R2] = ((if ((r4 and 0x8000) != 0) countlOne16(r4) else countlZero16(r4)) - 1) and 0xFFFF
                return
            }
        }
        // Base 101 group
        icount -= 2
        when (low) {
            0x140 -> { enableIrq = 0; enableFiq = 0 }
            0x141 -> { enableIrq = 1; enableFiq = 0 }
            0x142 -> { enableIrq = 0; enableFiq = 1 }
            0x143 -> { enableIrq = 1; enableFiq = 1 }
            0x148 -> enableIrq = 0
            0x149 -> enableIrq = 1
            0x14C -> enableFiq = 0
            0x14E -> enableFiq = 1
            0x165, 0x16D, 0x175, 0x17D -> Unit // NOP
            else -> badOp++
        }
    }

    private fun executeMuls(rd: Int, rs: Int, size: Int, rdSigned: Boolean) {
        val rdv = r[rd]
        val rsv = r[rs]
        var lres = 0L
        for (i in 0 until size) {
            val v = read16((rdv + i) and 0xFFFF)
            mulsValues[i] = v
            val rhs = read16((rsv + i) and 0xFFFF).toShort().toLong()
            val a = if (rdSigned) v.toShort().toLong() else v.toLong()
            lres += a * rhs
        }
        sb = 0
        if (firMove != 0) {
            for (i in size - 1 downTo 1) {
                write16((rdv + i) and 0xFFFF, mulsValues[i - 1])
            }
        }
        r[rd] = (r[rd] + size) and 0xFFFF
        r[rs] = (r[rs] + size) and 0xFFFF
        r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
        r[REG_R3] = (lres and 0xFFFFL).toInt()
    }

    private fun executeFxxx110Group(op: Int) {
        if (op == 0xFF80 && iso >= 20) {
            executeExtendedGroup()
            return
        }
        val rawSize = (op ushr 3) and 7
        val size = if (rawSize != 0) rawSize else 16
        executeMuls((op ushr 9) and 7, op and 7, size, rdSigned = true)
    }

    private fun executeFxxx111Group(op: Int) {
        executeMuls((op ushr 9) and 7, op and 7, ((op ushr 3) and 7) + 8, rdSigned = true)
    }

    private fun executeFxxxGroup(op: Int) {
        when ((op and 0x01C0) ushr 6) {
            0 -> executeFxxx000Group(op)
            1 -> executeFxxx001Group(op)
            2 -> executeFxxx010Group(op)
            3 -> executeFxxx011Group(op)
            4 -> executeFxxx100Group(op)
            5 -> executeFxxx101Group(op)
            6 -> executeFxxx110Group(op)
            7 -> executeFxxx111Group(op)
        }
    }

    private fun executeExtendedGroup() {
        val ximm = read16(lpc())
        addLpc(1)
        when ((ximm and 0x01F0) ushr 4) {
            0x00, 0x10 -> {
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                val b = r[ra]
                val c = r[rb]
                if (doBasicAluOps(aluop, b, c, b, ra != 7)) {
                    r[ra] = aluLres and 0xFFFF
                }
            }
            0x02 -> {
                val rb = ximm and 15
                var size = (ximm and 0x7000) ushr 12
                var rx = (ximm and 0x0E00) ushr 9
                if (size == 0) size = 8
                if ((ximm and 0x8000) != 0) {
                    while (size-- > 0) {
                        pushReg(r[(rx and 7) + 8], rb)
                        rx--
                    }
                } else {
                    while (size-- > 0) {
                        rx++
                        r[(rx and 7) + 8] = popReg(rb)
                    }
                }
            }
            0x04, 0x14 -> {
                val imm16 = read16(lpc())
                addLpc(1)
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                if (aluop == 0xD) badOp++
                if (doBasicAluOps(aluop, r[rb], imm16, 0, ra != 7)) {
                    r[ra] = aluLres and 0xFFFF
                }
            }
            0x06, 0x16 -> {
                val imm16 = read16(lpc())
                addLpc(1)
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                val c = read16(imm16)
                if (doBasicAluOps(aluop, r[rb], c, imm16, ra != 7)) {
                    r[ra] = aluLres and 0xFFFF
                }
            }
            0x07, 0x17 -> {
                val imm16 = read16(lpc())
                addLpc(1)
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                if (doBasicAluOps(aluop, r[ra], r[rb], imm16, true)) {
                    write16(imm16, aluLres)
                }
            }
            0x08, 0x09, 0x0A, 0x0B -> {
                val aluop = (ximm ushr 12) and 15
                val ry = (ximm and 7) + 8
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                val useDs = bit(ximm, 5) != 0
                val form = (ximm and 0x0018) ushr 3
                val r0 = r[rx]
                var r1 = 0
                var r2 = 0
                when (form) {
                    0 -> {
                        r2 = if (useDs) lregI(ry) else r[ry]
                        if (aluop != 0x0D) r1 = read16(r2)
                    }
                    1 -> {
                        r2 = if (useDs) lregI(ry) else r[ry]
                        if (aluop != 0x0D) r1 = read16(r2)
                        r[ry] = (r[ry] - 1) and 0xFFFF
                        if (r[ry] == 0xFFFF && useDs) r[REG_SR] = (r[REG_SR] - 0x0400) and 0xFFFF
                    }
                    2 -> {
                        r2 = if (useDs) lregI(ry) else r[ry]
                        if (aluop != 0x0D) r1 = read16(r2)
                        r[ry] = (r[ry] + 1) and 0xFFFF
                        if (r[ry] == 0x0000 && useDs) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                    }
                    3 -> {
                        r[ry] = (r[ry] + 1) and 0xFFFF
                        if (r[ry] == 0x0000 && useDs) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                        r2 = if (useDs) lregI(ry) else r[ry]
                        if (aluop != 0x0D) r1 = read16(r2)
                    }
                }
                if (doBasicAluOps(aluop, r0, r1, r2, aluop != 7)) {
                    r[rx] = aluLres and 0xFFFF
                }
            }
            0x18, 0x19, 0x1A, 0x1B -> {
                val aluop = (ximm ushr 12) and 15
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                val imm6 = ximm and 0x3F
                if (aluop == 0xD) badOp++
                if (doBasicAluOps(aluop, r[rx], imm6, 0, true)) {
                    r[rx] = aluLres and 0xFFFF
                }
            }
            0x0C, 0x0D, 0x0E, 0x0F -> {
                val aluop = (ximm ushr 12) and 15
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                val imm6 = ximm and 0x3F
                val addr = (r[REG_BP] + imm6) and 0xFFFF
                val c = read16(addr)
                if (doBasicAluOps(aluop, r[rx], c, addr, true)) {
                    r[rx] = aluLres and 0xFFFF
                }
            }
            0x1C, 0x1D, 0x1E, 0x1F -> {
                val aluop = (ximm ushr 12) and 15
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                val a6 = ximm and 0x3F
                val c = read16(a6)
                if (doBasicAluOps(aluop, r[rx], c, a6, true)) {
                    r[rx] = aluLres and 0xFFFF
                }
            }
            else -> badOp++
        }
    }

    fun writeState(out: DataOutputStream) {
        for (v in r) out.writeInt(v)
        for (v in secbank) out.writeInt(v)
        out.writeInt(enableIrq); out.writeInt(enableFiq)
        out.writeInt(irq); out.writeInt(fiq)
        out.writeInt(firMove); out.writeInt(sb); out.writeInt(aq)
        out.writeInt(fra); out.writeInt(bnk); out.writeInt(ine)
        out.writeInt(pri); out.writeInt(sirq); out.writeInt(icount)
        out.writeLong(cycles); out.writeInt(badOp)
    }

    fun readState(inp: DataInputStream) {
        for (i in r.indices) r[i] = inp.readInt()
        for (i in secbank.indices) secbank[i] = inp.readInt()
        enableIrq = inp.readInt(); enableFiq = inp.readInt()
        irq = inp.readInt(); fiq = inp.readInt()
        firMove = inp.readInt(); sb = inp.readInt(); aq = inp.readInt()
        fra = inp.readInt(); bnk = inp.readInt(); ine = inp.readInt()
        pri = inp.readInt(); sirq = inp.readInt(); icount = inp.readInt()
        cycles = inp.readLong(); badOp = inp.readInt()
    }
}
