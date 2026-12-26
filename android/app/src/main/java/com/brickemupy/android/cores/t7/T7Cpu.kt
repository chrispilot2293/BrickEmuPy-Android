package com.brickemupy.android.cores.t7

/**
 * Fast, zero-allocation NMOS 6502 CPU interpreter in pure Kotlin (ART) for
 * TamaTown Tama-Go and Tamagotchi Friends (GeneralPlus GPLB52320A SoC).
 */
class T7Cpu(
    private val readMem: (Int) -> Int,
    private val writeMem: (Int, Int) -> Unit
) {
    companion object {
        const val FLAG_C = 0x01
        const val FLAG_Z = 0x02
        const val FLAG_I = 0x04
        const val FLAG_D = 0x08
        const val FLAG_B = 0x10
        const val FLAG_U = 0x20
        const val FLAG_V = 0x40
        const val FLAG_N = 0x80
    }

    var a: Int = 0
    var x: Int = 0
    var y: Int = 0
    var s: Int = 0xFD
    var p: Int = FLAG_I or FLAG_U
    var pc: Int = 0

    private var extraCycles: Int = 0

    private fun rd(addr: Int): Int = readMem(addr and 0xFFFF) and 0xFF
    private fun wr(addr: Int, v: Int) = writeMem(addr and 0xFFFF, v and 0xFF)

    private fun rd16(addr: Int): Int = rd(addr) or (rd(addr + 1) shl 8)

    private fun rd16Bug(addr: Int): Int {
        val hi = (addr and 0xFF00) or ((addr + 1) and 0x00FF)
        return rd(addr) or (rd(hi) shl 8)
    }

    private fun push(v: Int) {
        wr(0x100 or s, v)
        s = (s - 1) and 0xFF
    }

    private fun pop(): Int {
        s = (s + 1) and 0xFF
        return rd(0x100 or s)
    }

    private fun setNz(v: Int) {
        val b = v and 0xFF
        p = (p and (FLAG_N or FLAG_Z).inv()) or (b and 0x80) or (if (b == 0) FLAG_Z else 0)
    }

    private fun fetch(): Int {
        val v = rd(pc)
        pc = (pc + 1) and 0xFFFF
        return v
    }

    private fun fetch16(): Int {
        val v = rd16(pc)
        pc = (pc + 2) and 0xFFFF
        return v
    }

    fun reset() {
        a = 0; x = 0; y = 0
        s = 0xFD
        p = FLAG_I or FLAG_U
        pc = rd16(0xFFFC)
    }

    fun irq(vector: Int): Boolean {
        if ((p and FLAG_I) != 0) return false
        push((pc ushr 8) and 0xFF)
        push(pc and 0xFF)
        push((p and FLAG_B.inv()) or FLAG_U)
        p = p or FLAG_I
        pc = rd16(vector)
        return true
    }

    fun nmi(vector: Int) {
        push((pc ushr 8) and 0xFF)
        push(pc and 0xFF)
        push((p and FLAG_B.inv()) or FLAG_U)
        p = p or FLAG_I
        pc = rd16(vector)
    }

    private fun adc(v: Int) {
        val carry = p and FLAG_C
        if ((p and FLAG_D) != 0) {
            var lo = (a and 0x0F) + (v and 0x0F) + carry
            var hi = (a ushr 4) + (v ushr 4)
            val bin = a + v + carry
            if (lo > 9) { lo += 6; hi++ }
            p = p and (FLAG_Z or FLAG_N or FLAG_V or FLAG_C).inv()
            if ((bin and 0xFF) == 0) p = p or FLAG_Z
            if ((hi and 0x08) != 0) p = p or FLAG_N
            if (((a xor v).inv() and (a xor (hi shl 4)) and 0x80) != 0) p = p or FLAG_V
            if (hi > 9) hi += 6
            if (hi > 15) p = p or FLAG_C
            a = ((hi shl 4) or (lo and 0x0F)) and 0xFF
        } else {
            val r = a + v + carry
            p = p and (FLAG_V or FLAG_C).inv()
            if (((a xor v).inv() and (a xor r) and 0x80) != 0) p = p or FLAG_V
            if (r > 0xFF) p = p or FLAG_C
            a = r and 0xFF
            setNz(a)
        }
    }

    private fun sbc(v: Int) {
        val borrow = if ((p and FLAG_C) != 0) 0 else 1
        val r = a - v - borrow
        var flags = p and (FLAG_V or FLAG_C or FLAG_N or FLAG_Z).inv()
        if (((a xor v) and (a xor r) and 0x80) != 0) flags = flags or FLAG_V
        if (r >= 0) flags = flags or FLAG_C
        if ((r and 0xFF) == 0) flags = flags or FLAG_Z
        if ((r and 0x80) != 0) flags = flags or FLAG_N
        if ((p and FLAG_D) != 0) {
            var lo = (a and 0x0F) - (v and 0x0F) - borrow
            var hi = (a ushr 4) - (v ushr 4)
            if (lo < 0) { lo -= 6; hi-- }
            if (hi < 0) hi -= 6
            a = (((hi and 0x0F) shl 4) or (lo and 0x0F)) and 0xFF
        } else {
            a = r and 0xFF
        }
        p = flags
    }

    private fun cmp(reg: Int, v: Int) {
        val r = reg - v
        p = (p and FLAG_C.inv()) or (if (reg >= v) FLAG_C else 0)
        setNz(r)
    }

    private fun asl(v: Int): Int {
        p = (p and FLAG_C.inv()) or ((v ushr 7) and 1)
        val r = (v shl 1) and 0xFF
        setNz(r)
        return r
    }

    private fun lsr(v: Int): Int {
        p = (p and FLAG_C.inv()) or (v and 1)
        val r = (v ushr 1) and 0xFF
        setNz(r)
        return r
    }

    private fun rol(v: Int): Int {
        val r = ((v shl 1) or (p and FLAG_C)) and 0xFF
        p = (p and FLAG_C.inv()) or ((v ushr 7) and 1)
        setNz(r)
        return r
    }

    private fun ror(v: Int): Int {
        val r = ((v ushr 1) or ((p and FLAG_C) shl 7)) and 0xFF
        p = (p and FLAG_C.inv()) or (v and 1)
        setNz(r)
        return r
    }

    private fun branch(cond: Boolean): Int {
        val off = fetch().toByte().toInt()
        if (!cond) return 2
        val old = pc
        pc = (pc + off) and 0xFFFF
        return if (((old xor pc) and 0xFF00) != 0) 4 else 3
    }

    private fun aZp(): Int = fetch()
    private fun aZpx(): Int = (fetch() + x) and 0xFF
    private fun aZpy(): Int = (fetch() + y) and 0xFF
    private fun aAbs(): Int = fetch16()

    private fun aAbsx(trackCross: Boolean): Int {
        val b = fetch16()
        val addr = (b + x) and 0xFFFF
        if (trackCross && ((addr xor b) and 0xFF00) != 0) extraCycles++
        return addr
    }

    private fun aAbsy(trackCross: Boolean): Int {
        val b = fetch16()
        val addr = (b + y) and 0xFFFF
        if (trackCross && ((addr xor b) and 0xFF00) != 0) extraCycles++
        return addr
    }

    private fun aIndx(): Int {
        val z = (fetch() + x) and 0xFF
        return rd(z) or (rd((z + 1) and 0xFF) shl 8)
    }

    private fun aIndy(trackCross: Boolean): Int {
        val z = fetch()
        val b = rd(z) or (rd((z + 1) and 0xFF) shl 8)
        val addr = (b + y) and 0xFFFF
        if (trackCross && ((addr xor b) and 0xFF00) != 0) extraCycles++
        return addr
    }

    private var g1Cyc: Int = 2

    private fun g1Addr(op: Int, store: Boolean): Int {
        return when ((op ushr 2) and 7) {
            0 -> { g1Cyc = 6; aIndx() }
            1 -> { g1Cyc = 3; aZp() }
            3 -> { g1Cyc = 4; aAbs() }
            4 -> { g1Cyc = if (store) 6 else 5; aIndy(!store) }
            5 -> { g1Cyc = 4; aZpx() }
            6 -> { g1Cyc = if (store) 5 else 4; aAbsy(!store) }
            7 -> { g1Cyc = if (store) 5 else 4; aAbsx(!store) }
            else -> { g1Cyc = 2; 0 }
        }
    }

    fun step(): Int {
        val op = fetch()
        extraCycles = 0
        when (op) {
            // Group 1 immediate
            0x09 -> { a = (a or fetch()) and 0xFF; setNz(a); return 2 }
            0x29 -> { a = (a and fetch()) and 0xFF; setNz(a); return 2 }
            0x49 -> { a = (a xor fetch()) and 0xFF; setNz(a); return 2 }
            0x69 -> { adc(fetch()); return 2 }
            0xA9 -> { a = fetch(); setNz(a); return 2 }
            0xC9 -> { cmp(a, fetch()); return 2 }
            0xE9 -> { sbc(fetch()); return 2 }

            // Group 1 memory
            0x01, 0x05, 0x0D, 0x11, 0x15, 0x19, 0x1D -> {
                val addr = g1Addr(op, false); a = (a or rd(addr)) and 0xFF; setNz(a); return g1Cyc + extraCycles
            }
            0x21, 0x25, 0x2D, 0x31, 0x35, 0x39, 0x3D -> {
                val addr = g1Addr(op, false); a = (a and rd(addr)) and 0xFF; setNz(a); return g1Cyc + extraCycles
            }
            0x41, 0x45, 0x4D, 0x51, 0x55, 0x59, 0x5D -> {
                val addr = g1Addr(op, false); a = (a xor rd(addr)) and 0xFF; setNz(a); return g1Cyc + extraCycles
            }
            0x61, 0x65, 0x6D, 0x71, 0x75, 0x79, 0x7D -> {
                val addr = g1Addr(op, false); adc(rd(addr)); return g1Cyc + extraCycles
            }
            0x81, 0x85, 0x8D, 0x91, 0x95, 0x99, 0x9D -> {
                val addr = g1Addr(op, true); wr(addr, a); return g1Cyc
            }
            0xA1, 0xA5, 0xAD, 0xB1, 0xB5, 0xB9, 0xBD -> {
                val addr = g1Addr(op, false); a = rd(addr); setNz(a); return g1Cyc + extraCycles
            }
            0xC1, 0xC5, 0xCD, 0xD1, 0xD5, 0xD9, 0xDD -> {
                val addr = g1Addr(op, false); cmp(a, rd(addr)); return g1Cyc + extraCycles
            }
            0xE1, 0xE5, 0xED, 0xF1, 0xF5, 0xF9, 0xFD -> {
                val addr = g1Addr(op, false); sbc(rd(addr)); return g1Cyc + extraCycles
            }

            // Shifts / inc / dec
            0x0A -> { a = asl(a); return 2 }
            0x4A -> { a = lsr(a); return 2 }
            0x2A -> { a = rol(a); return 2 }
            0x6A -> { a = ror(a); return 2 }
            0x06, 0x16, 0x0E, 0x1E,
            0x46, 0x56, 0x4E, 0x5E,
            0x26, 0x36, 0x2E, 0x3E,
            0x66, 0x76, 0x6E, 0x7E,
            0xC6, 0xD6, 0xCE, 0xDE,
            0xE6, 0xF6, 0xEE, 0xFE -> {
                val addr: Int
                val cyc: Int
                when (op and 0x1C) {
                    0x04 -> { addr = aZp(); cyc = 5 }
                    0x14 -> { addr = aZpx(); cyc = 6 }
                    0x0C -> { addr = aAbs(); cyc = 6 }
                    else -> { addr = aAbsx(false); cyc = 7 }
                }
                var v = rd(addr)
                v = when (op and 0xE0) {
                    0x00 -> asl(v)
                    0x40 -> lsr(v)
                    0x20 -> rol(v)
                    0x60 -> ror(v)
                    0xC0 -> ((v - 1) and 0xFF).also { setNz(it) }
                    else -> ((v + 1) and 0xFF).also { setNz(it) }
                }
                wr(addr, v)
                return cyc
            }

            // Loads / stores X Y
            0xA2 -> { x = fetch(); setNz(x); return 2 }
            0xA6 -> { x = rd(aZp()); setNz(x); return 3 }
            0xB6 -> { x = rd(aZpy()); setNz(x); return 4 }
            0xAE -> { x = rd(aAbs()); setNz(x); return 4 }
            0xBE -> { val addr = aAbsy(true); x = rd(addr); setNz(x); return 4 + extraCycles }
            0xA0 -> { y = fetch(); setNz(y); return 2 }
            0xA4 -> { y = rd(aZp()); setNz(y); return 3 }
            0xB4 -> { y = rd(aZpx()); setNz(y); return 4 }
            0xAC -> { y = rd(aAbs()); setNz(y); return 4 }
            0xBC -> { val addr = aAbsx(true); y = rd(addr); setNz(y); return 4 + extraCycles }
            0x86 -> { wr(aZp(), x); return 3 }
            0x96 -> { wr(aZpy(), x); return 4 }
            0x8E -> { wr(aAbs(), x); return 4 }
            0x84 -> { wr(aZp(), y); return 3 }
            0x94 -> { wr(aZpx(), y); return 4 }
            0x8C -> { wr(aAbs(), y); return 4 }

            // Compares X Y & BIT
            0xE0 -> { cmp(x, fetch()); return 2 }
            0xE4 -> { cmp(x, rd(aZp())); return 3 }
            0xEC -> { cmp(x, rd(aAbs())); return 4 }
            0xC0 -> { cmp(y, fetch()); return 2 }
            0xC4 -> { cmp(y, rd(aZp())); return 3 }
            0xCC -> { cmp(y, rd(aAbs())); return 4 }
            0x24, 0x2C -> {
                val v = rd(if (op == 0x24) aZp() else aAbs())
                p = (p and (FLAG_N or FLAG_V or FLAG_Z).inv()) or (v and 0xC0) or (if ((a and v) == 0) FLAG_Z else 0)
                return if (op == 0x24) 3 else 4
            }

            // Register transfers & inc/dec
            0xAA -> { x = a; setNz(x); return 2 }
            0x8A -> { a = x; setNz(a); return 2 }
            0xA8 -> { y = a; setNz(y); return 2 }
            0x98 -> { a = y; setNz(a); return 2 }
            0xBA -> { x = s; setNz(x); return 2 }
            0x9A -> { s = x; return 2 }
            0xE8 -> { x = (x + 1) and 0xFF; setNz(x); return 2 }
            0xCA -> { x = (x - 1) and 0xFF; setNz(x); return 2 }
            0xC8 -> { y = (y + 1) and 0xFF; setNz(y); return 2 }
            0x88 -> { y = (y - 1) and 0xFF; setNz(y); return 2 }

            // Stack
            0x48 -> { push(a); return 3 }
            0x68 -> { a = pop(); setNz(a); return 4 }
            0x08 -> { push(p or FLAG_B or FLAG_U); return 3 }
            0x28 -> { p = (pop() and FLAG_B.inv()) or FLAG_U; return 4 }

            // Flags
            0x18 -> { p = p and FLAG_C.inv(); return 2 }
            0x38 -> { p = p or FLAG_C; return 2 }
            0x58 -> { p = p and FLAG_I.inv(); return 2 }
            0x78 -> { p = p or FLAG_I; return 2 }
            0xB8 -> { p = p and FLAG_V.inv(); return 2 }
            0xD8 -> { p = p and FLAG_D.inv(); return 2 }
            0xF8 -> { p = p or FLAG_D; return 2 }

            // Branches
            0x10 -> return branch((p and FLAG_N) == 0)
            0x30 -> return branch((p and FLAG_N) != 0)
            0x50 -> return branch((p and FLAG_V) == 0)
            0x70 -> return branch((p and FLAG_V) != 0)
            0x90 -> return branch((p and FLAG_C) == 0)
            0xB0 -> return branch((p and FLAG_C) != 0)
            0xD0 -> return branch((p and FLAG_Z) == 0)
            0xF0 -> return branch((p and FLAG_Z) != 0)

            // Jumps & interrupts
            0x4C -> { pc = fetch16(); return 3 }
            0x6C -> { pc = rd16Bug(fetch16()); return 5 }
            0x20 -> {
                val addr = fetch16()
                val ret = (pc - 1) and 0xFFFF
                push((ret ushr 8) and 0xFF)
                push(ret and 0xFF)
                pc = addr
                return 6
            }
            0x60 -> {
                val lo = pop()
                val hi = pop()
                pc = ((lo or (hi shl 8)) + 1) and 0xFFFF
                return 6
            }
            0x40 -> {
                p = (pop() and FLAG_B.inv()) or FLAG_U
                val lo = pop()
                val hi = pop()
                pc = lo or (hi shl 8)
                return 6
            }
            0x00 -> {
                pc = (pc + 1) and 0xFFFF
                push((pc ushr 8) and 0xFF)
                push(pc and 0xFF)
                push(p or FLAG_B or FLAG_U)
                p = p or FLAG_I
                pc = rd16(0xFFFE)
                return 7
            }
            0xEA -> return 2

            else -> {
                when (op and 0x1F) {
                    0x00, 0x02, 0x09, 0x0B, 0x04, 0x14, 0x01, 0x03,
                    0x05, 0x06, 0x07, 0x11, 0x13, 0x15, 0x16, 0x17 -> pc = (pc + 1) and 0xFFFF
                    0x0C, 0x0D, 0x0E, 0x0F, 0x19, 0x1B, 0x1C, 0x1D, 0x1E, 0x1F -> pc = (pc + 2) and 0xFFFF
                }
                return 2
            }
        }
    }
}
