package com.brickemupy.android.cores.smart

/**
 * GeneralPlus GPL951 / SPG2xx PPU (4 tile/line layers + 256 sprites + alpha blending)
 * ported faithfully from `tamagotchi-libretro/src/gpl_ppu.c` (GPLv3).
 */
class GplPpu {
    val line = IntArray(640) // 16-bit XRGB555 values per scanline (bit 15 = transparent)

    companion object {
        private val BLV = intArrayOf(8, 16, 24, 32)
        private fun mixc(b: Int, t: Int, al: Int): Int = (((0x20 - al) * b + al * t) ushr 5) and 31
    }

    private fun tilestrip(
        rd: (Int) -> Int,
        palMem: ShortArray,
        sw: Int,
        mask: Int,
        blend: Boolean,
        flipx: Boolean,
        th: Int,
        tw: Int,
        gfx: Int,
        tile: Int,
        tsl: Int,
        drawx: Int,
        flipy: Boolean,
        paloff: Int,
        bpp: Int,
        bpr: Int,
        wpt: Int,
        bl: Int
    ) {
        val yf = if (flipy) th - 1 else 0
        var m = gfx + wpt * tile + bpr * (tsl xor yf)
        var bits = 0
        var nb = 0
        for (i in 0 until tw) {
            val x = if (flipx) tw - 1 - i else i
            val pos = (drawx + x) and mask
            bits = bits shl bpp
            if (nb < bpp) {
                var b = rd(m++ and 0x7FFFFFF) and 0xFFFF
                b = ((b shl 8) or (b ushr 8)) and 0xFFFF
                bits = bits or (b shl (bpp - nb))
                nb += 16
            }
            nb -= bpp
            val pal = paloff + (bits ushr 16)
            bits = bits and 0xFFFF
            if (pos in 0 until sw) {
                val rgb = palMem[pal and 0x3FF].toInt() and 0xFFFF
                if ((rgb and 0x8000) == 0) {
                    val o = line[pos]
                    if (blend && (o and 0x8000) == 0) {
                        val r = mixc((o ushr 10) and 31, (rgb ushr 10) and 31, bl)
                        val g = mixc((o ushr 5) and 31, (rgb ushr 5) and 31, bl)
                        val b = mixc(o and 31, rgb and 31, bl)
                        line[pos] = (r shl 10) or (g shl 5) or b
                    } else {
                        line[pos] = rgb
                    }
                }
            }
        }
    }

    private fun linemap(
        rd: (Int) -> Int,
        palMem: ShortArray,
        sl: Int,
        gfx: Int,
        scrollY: Int,
        r0: Int,
        r1: Int,
        r2: Int,
        r3: Int,
        w: Int
    ) {
        val real = (sl + scrollY) and 0xFF
        val tile = rd((r2 + real) and 0x7FFFFFF) and 0xFFFF
        var pa = rd((r3 + (real ushr 1)) and 0x7FFFFFF) and 0xFFFF
        pa = if ((sl and 1) != 0) (pa ushr 8) and 0xFF else pa and 0xFF
        var src = (tile or (pa shl 16)) + gfx
        if ((r1 and 0x80) != 0) {
            for (i in 0 until w) {
                val d = rd((src + i) and 0x7FFFFFF) and 0xFFFF
                if ((d and 0x8000) == 0) line[i] = d and 0x7FFF
            }
            return
        }
        val bpp = ((r0 and 3) + 1) shl 1
        var paloff = (r0 and 0x0F00) ushr 4
        paloff = (paloff ushr bpp) shl bpp
        var bits = 0
        var nb = 0
        for (i in 0 until w) {
            bits = bits shl bpp
            if (nb < bpp) {
                var b = rd(src++ and 0x7FFFFFF) and 0xFFFF
                b = ((b shl 8) or (b ushr 8)) and 0xFFFF
                bits = bits or (b shl (bpp - nb))
                nb += 16
            }
            nb -= bpp
            val pal = paloff + (bits ushr 16)
            bits = bits and 0xFFFF
            val rgb = palMem[pal and 0x3FF].toInt() and 0xFFFF
            if ((rgb and 0x8000) == 0) line[i] = rgb
        }
    }

    private fun page(
        rd: (Int) -> Int,
        io: ShortArray,
        palMem: ShortArray,
        sl: Int,
        prio: Int,
        gmsb: Int,
        glsb: Int,
        scrollX: Int,
        scrollY: Int,
        r0: Int,
        r1: Int,
        r2: Int,
        r3: Int,
        w: Int
    ) {
        if ((r1 and 8) == 0 || ((r0 and 0x3000) ushr 12) != prio) return
        val r7f = io[0x7F].toInt() and 0xFFFF
        val bl = BLV[io[0x2A].toInt() and 3]
        val gfx = if ((r7f and 0x40) != 0) (((gmsb and 0x7FF) shl 16) or glsb) else (glsb * 0x40)
        if ((r1 and 1) != 0) {
            linemap(rd, palMem, sl, gfx, scrollY, r0, r1, r2, r3, w)
            return
        }
        var totalWidth = 512
        var ymask = 0x100
        var sw = 320
        if ((r0 and 0x8000) != 0) {
            totalWidth = 1024; ymask = 0x200; sw = 640
        }
        if ((r0 and 0x4000) != 0) ymask = ymask shl 1
        ymask--

        val tileWidth = (r0 and 0x30) ushr 4
        val th = 8 shl ((r0 and 0xC0) ushr 6)
        val tw = 8 shl tileWidth
        val tcx = totalWidth / tw
        val by = (sl + scrollY) and ymask
        val y0 = by / th
        val tsl = by % th
        val bpp = ((r0 and 3) + 1) shl 1
        val bpr = (bpp * tw) ushr 4
        val wpt = if ((r7f and 4) != 0) 8 else bpr * th
        var rx = scrollX
        if ((r1 and 0x10) != 0) rx += io[0x100 + (sl and 0xFF)].toInt() // signed 16-bit row scroll
        val up = rx shr (tileWidth + 3)
        val endpos = (sw + tw) / tw

        for (x0 in 0 until endpos) {
            val rx0 = (x0 + up) and (tcx - 1)
            val ta = rx0 + tcx * y0
            var tile = if ((r1 and 4) != 0) rd(r2) else rd(r2 + ta)
            tile = tile and 0xFFFF
            if (tile == 0 && (r7f and 2) != 0) continue
            var ta2 = r0
            var tc = r1
            if ((r7f and 4) != 0) {
                var ex = if ((tc and 4) != 0) rd(r3) else rd(r3 + (ta ushr 1))
                ex = if ((rx0 and 1) != 0) (ex ushr 8) and 0xFF else ex and 0xFF
                tile = tile or (ex shl 16)
            } else if ((tc and 2) == 0) {
                var ex = if ((tc and 4) != 0) rd(r3) else rd(r3 + (ta ushr 1))
                ex = if ((rx0 and 1) != 0) (ex ushr 8) and 0xFF else ex and 0xFF
                ta2 = (ta2 and 0x0C.inv()) or ((ex ushr 2) and 0x0C)
                ta2 = (ta2 and 0xF00.inv()) or ((ex shl 8) and 0xF00)
                tc = (tc and 0x100.inv()) or ((ex shl 2) and 0x100)
            }
            var paloff = (ta2 and 0x0F00) ushr 4
            if ((gmsb and 0x8000) != 0) paloff = paloff or 0x200
            paloff = (paloff ushr bpp) shl bpp
            tilestrip(
                rd, palMem, sw, totalWidth - 1,
                blend = (tc and 0x100) != 0,
                flipx = (ta2 and 4) != 0,
                th = th, tw = tw, gfx = gfx, tile = tile, tsl = tsl,
                drawx = x0 * tw - (rx and (tw - 1)),
                flipy = (ta2 and 8) != 0,
                paloff = paloff, bpp = bpp, bpr = bpr, wpt = wpt, bl = bl
            )
        }
    }

    private fun sprites(
        rd: (Int) -> Int,
        io: ShortArray,
        palMem: ShortArray,
        sprMem: ShortArray,
        sl: Int,
        prio: Int,
        gfx: Int
    ) {
        val r42 = io[0x42].toInt() and 0xFFFF
        val r7f = io[0x7F].toInt() and 0xFFFF
        if ((r42 and 1) == 0) return
        var lim = (r42 ushr 8) and 0xFF
        if (lim == 0) lim = 0x100
        val r3a = io[0x3A].toInt() and 0xFFFF

        for (n in 0 until lim) {
            val base = n shl 2
            var tile = sprMem[base].toInt() and 0xFFFF
            val attr = sprMem[base + 3].toInt() and 0xFFFF
            if (tile == 0 || ((attr and 0x3000) ushr 12) != prio) continue

            var x = sprMem[base + 1].toInt() // signed 16-bit
            var y = sprMem[base + 2].toInt() // signed 16-bit
            val th = 8 shl ((attr and 0xC0) ushr 6)
            val tw = 8 shl ((attr and 0x30) ushr 4)
            if ((r42 and 2) == 0) {
                x = 160 + x - (tw ushr 1)
                y = 128 - y - (th ushr 1)
            }
            x = x and 0x1FF
            y = y and 0x1FF
            val first = y
            val last = (y + th - 1) and 0x1FF
            val blend = (attr and 0x4000) != 0
            var fx = (attr and 4) != 0
            var fy = (attr and 8) != 0
            val bpp = ((attr and 3) + 1) shl 1
            val bpr = (bpp * tw) ushr 4
            var wpt = bpr * th
            var bl: Int
            if ((r7f and 0x200) != 0) {
                fx = false; fy = false
                val ext = sprMem[(base + 0x400) and 0x7FF].toInt() and 0xFFFF
                tile = tile or ((ext and 0xFF) shl 16)
                bl = (ext and 0x3F00) ushr 8
            } else {
                val ext = sprMem[(base ushr 2) + 0x400].toInt() and 0xFFFF
                tile = tile or ((ext and 0xFF) shl 16)
                bl = (ext and 0x3F00) ushr 8
            }
            bl = bl ushr 1
            if ((r42 and 0x10) != 0) wpt = 8 else tile = tile and 0xFFFF
            var paloff = (attr and 0x0F00) ushr 4
            if ((r3a and 1) != 0) paloff = paloff or 0x100
            if ((attr and 0x8000) != 0) paloff = paloff or 0x200
            paloff = (paloff ushr bpp) shl bpp

            for (k in 0 until 2) {
                var f = first
                var l = last
                if (first > last) {
                    if (k == 0) f = first - 512 else l = last + 512
                } else if (k != 0) break
                val sx = sl - f
                if (sx >= 0 && sl <= l) {
                    tilestrip(
                        rd, palMem, 320, 0x1FF,
                        blend, fx, th, tw, gfx, tile, sx, x, fy, paloff, bpp, bpr, wpt, bl
                    )
                }
            }
        }
    }

    /**
     * Renders the 128x128 centered crop (`x = 96..223, y = 0..127` of the 320x128 GPL951 raster)
     * directly into [outArgb] (`0xFFRRGGBB`).
     */
    fun render128(
        rd: (Int) -> Int,
        io: ShortArray,
        palMem: ShortArray,
        sprMem: ShortArray,
        outArgb: IntArray
    ) {
        fun r(addr: Int): Int = io[addr - 0x7000].toInt() and 0xFFFF
        val s0x = r(0x7010); val s0y = r(0x7011)
        val g00 = r(0x7012); val g01 = r(0x7013); val g02 = r(0x7014); val g03 = r(0x7015)
        val s1x = r(0x7016); val s1y = r(0x7017)
        val g10 = r(0x7018); val g11 = r(0x7019); val g12 = r(0x701A); val g13 = r(0x701B)
        val s2x = r(0x7000); val s2y = r(0x7001)
        val g20 = r(0x7004); val g21 = r(0x7005); val g22 = r(0x7006); val g23 = r(0x7007)
        val s3x = r(0x7008); val s3y = r(0x7009)
        val g30 = r(0x700C); val g31 = r(0x700D); val g32 = r(0x700E); val g33 = r(0x700F)
        val r7f = r(0x707F)
        val sgfx = if ((r7f and 0x40) != 0) (((r(0x702D) and 0x7FF) shl 16) or r(0x7022)) else (r(0x7022) * 0x40)
        val m0 = r(0x702B); val l0 = r(0x7020)
        val m1 = r(0x702C); val l1 = r(0x7021)
        val m2 = r(0x702E); val l2 = r(0x7023)
        val m3 = r(0x702F); val l3 = r(0x7024)

        val alpha = 0xFF000000.toInt()
        for (y in 0 until 128) {
            line.fill(0, 0, 320)
            for (pr in 0 until 4) {
                page(rd, io, palMem, y, pr, m0, l0, s0x, s0y, g00, g01, g02, g03, 320)
                page(rd, io, palMem, y, pr, m1, l1, s1x, s1y, g10, g11, g12, g13, 320)
                page(rd, io, palMem, y, pr, m2, l2, s2x, s2y, g20, g21, g22, g23, 320)
                page(rd, io, palMem, y, pr, m3, l3, s3x, s3y, g30, g31, g32, g33, 320)
                sprites(rd, io, palMem, sprMem, y, pr, sgfx)
            }
            val rowOff = y shl 7
            for (x in 0 until 128) {
                val raw = line[96 + x]
                val c = if ((raw and 0x8000) != 0) 0 else raw
                val rv = (c ushr 10) and 31
                val gv = (c ushr 5) and 31
                val bv = c and 31
                outArgb[rowOff + x] = alpha or
                    (((rv shl 3) or (rv ushr 2)) shl 16) or
                    (((gv shl 3) or (gv ushr 2)) shl 8) or
                    ((bv shl 3) or (bv ushr 2))
            }
        }
    }
}
