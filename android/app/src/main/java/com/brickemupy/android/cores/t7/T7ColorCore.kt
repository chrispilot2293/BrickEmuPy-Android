package com.brickemupy.android.cores.t7

import com.brickemupy.android.cores.KotlinColorCore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.ArrayDeque

/**
 * Pure Kotlin (ART) emulator for **TamaTown Tama-Go** (640 KiB, 20 banks) and
 * **Tamagotchi Friends** (768 KiB, 23 banks, static offset 0x4000) on the GeneralPlus
 * GPLB52320A 6502 SoC, ported from `WavieGotchi/TamaNest` (`main/classic/t7`) and
 * `TryTheSauceBoss/tamagotchi-libretro` (`src/tamago.c`).
 *
 * Features:
 * - 48x31 4-shade grayscale dot-matrix LCD + 10 surrounding icons rendered into 144x128 ARGB8888
 * - 64 KiB bit-banged I2C EEPROM (`flushSave` persistence)
 * - Cycle-integrated dual-DAC 32 kHz -> 44.1 kHz PCM audio via [drainPcmSamples]
 * - Live two-instance **Tamagotchi Friends <-> Friends BUMP** RF frame exchange via [setLinkPeer]
 */
class T7ColorCore private constructor(
    private val rom: ByteArray,
    val isFriends: Boolean,
    private val defaultSavPath: String?
) : KotlinColorCore {

    companion object {
        private const val FCPU: Long = 16_000_000L
        private const val PAGE_SIZE: Int = 0x8000
        private const val GRAN: Int = 512
        private const val SND_RATE: Int = 32_000
        private const val SND_BIN: Long = FCPU / SND_RATE // 500 ticks
        private const val SND_BUF: Int = 8192
        private const val OUT_AUDIO_RATE: Int = 44_100
        private val STATE_MAGIC = "T7KT0001".encodeToByteArray()

        // I/O register offsets from 0x3000
        private const val R_BANK = 0x00
        private const val R_CLKCTL = 0x01
        private const val R_WAKEEN = 0x07
        private const val R_WAKEFL = 0x08
        private const val R_PADATA = 0x12
        private const val R_PBDATA = 0x16
        private const val R_PCDATA = 0x19
        private const val R_TIMBASE = 0x30
        private const val R_TIMCTL = 0x31
        private const val R_TM0LO = 0x32
        private const val R_TM0HI = 0x33
        private const val R_TM1LO = 0x34
        private const val R_TM1HI = 0x35
        private const val R_LCDSEG = 0x44
        private const val R_LCDCOM = 0x45
        private const val R_INTCTLLO = 0x70
        private const val R_INTCTLMI = 0x71
        private const val R_INTCLRLO = 0x73
        private const val R_INTCLRMI = 0x74
        private const val R_NMICTL = 0x76
        private const val R_LVCTL = 0x77
        private const val R_IFFPCLR = 0x90
        private const val R_IF8KCLR = 0x93
        private const val R_IF2KCLR = 0x94
        private const val R_IFTM0CLR = 0x97
        private const val R_IFTBLCLR = 0x9A
        private const val R_IFTBHCLR = 0x9B
        private const val R_IFTM1CLR = 0x9D

        private const val WAKE_KEY = 0x01
        private const val WAKE_TBL = 0x02
        private const val WAKE_T0 = 0x04
        private const val WAKE_TBH = 0x08
        private const val WAKE_T1 = 0x10

        private val IRQ_BITS = intArrayOf(1 shl 0, 1 shl 1, 1 shl 2, 1 shl 3, 1 shl 4, 1 shl 7, 1 shl 10, 1 shl 11, 1 shl 13)
        private val IRQ_VECS = intArrayOf(0xFFCE, 0xFFCC, 0xFFCA, 0xFFC8, 0xFFC6, 0xFFC0, 0xFFDA, 0xFFD8, 0xFFD4)

        private val TBL_TABLE = intArrayOf((FCPU / 2).toInt(), (FCPU / 8).toInt(), (FCPU / 4).toInt(), (FCPU / 16).toInt())
        private val TBH_TABLE = intArrayOf((FCPU / 128).toInt(), (FCPU / 512).toInt(), (FCPU / 256).toInt(), (FCPU / 1000).toInt())
        private val T0A_TABLE = intArrayOf(0, 1, (FCPU / 32767).toInt(), 1, 0, 0, 0, 0)
        private val T0B_TABLE = intArrayOf(0, 0, 0, 0, (FCPU / 2).toInt(), (FCPU / 8).toInt(), (FCPU / 32).toInt(), (FCPU / 64).toInt())
        private val T1_TABLE = intArrayOf(0, 1, 1, 0)
        private val CPU_DIV_TABLE = intArrayOf(2, 4, 8, 16, 32, 64, 128, 0)

        private const val I2C_IDLE = 0
        private const val I2C_RX = 1
        private const val I2C_RX_ACK = 2
        private const val I2C_TX = 3
        private const val I2C_TX_ACK = 4

        /** Crisp 12x12 pictograms for the 10 Tama-Go / Friends status icons (top 5 + bottom 5). */
        private val ICON_GLYPHS: Array<Array<String>> = arrayOf(
            // 0: Stats / Meter
            arrayOf(
                "............",
                ".##########.",
                ".#........#.",
                ".#.##..##.#.",
                ".#.##..##.#.",
                ".#.##..##.#.",
                ".#....###.#.",
                ".#.##.###.#.",
                ".#.##.###.#.",
                ".#........#.",
                ".##########.",
                "............"
            ),
            // 1: Food (Fork & Spoon)
            arrayOf(
                "............",
                "..#.#.#..##.",
                "..#.#.#.###.",
                "..#.#.#.###.",
                "..#####.###.",
                "...###...##.",
                "....#....#..",
                "....#....#..",
                "....#....#..",
                "....#....#..",
                "...###..###.",
                "............"
            ),
            // 2: Toilet (Duck)
            arrayOf(
                "............",
                "......###...",
                ".....#...#..",
                ".....#.#.##.",
                "......###...",
                "..#..#...#..",
                "..####....#.",
                "..#.......#.",
                "...#.....#..",
                "....#####...",
                "............",
                "............"
            ),
            // 3: Door / Games / Shop
            arrayOf(
                "............",
                "...######...",
                "..#......#..",
                "..#......#..",
                "..#.....##..",
                "..#.....##..",
                "..#......#..",
                "..#......#..",
                "..#......#..",
                "..########..",
                "............",
                "............"
            ),
            // 4: Connect / Heart-BUMP
            arrayOf(
                "............",
                "..###..###..",
                ".#####.####.",
                ".##########.",
                ".##########.",
                "..########..",
                "...######...",
                "....####....",
                ".....##.....",
                "............",
                "............",
                "............"
            ),
            // 5: Chest / Items
            arrayOf(
                "............",
                ".##########.",
                ".#........#.",
                ".####..####.",
                ".###.##.###.",
                ".##########.",
                ".#........#.",
                ".#........#.",
                ".#........#.",
                ".##########.",
                "............",
                "............"
            ),
            // 6: Medicine / First Aid
            arrayOf(
                "............",
                "....####....",
                "....#..#....",
                ".####..####.",
                ".#........#.",
                ".#........#.",
                ".####..####.",
                "....#..#....",
                "....####....",
                "............",
                "............",
                "............"
            ),
            // 7: Light / Mail
            arrayOf(
                "............",
                "....####....",
                "..##....##..",
                ".#........#.",
                ".#........#.",
                "..#......#..",
                "...#....#...",
                "....####....",
                "....####....",
                ".....##.....",
                "............",
                "............"
            ),
            // 8: Notebook / Friends List
            arrayOf(
                "............",
                "..########..",
                ".##......#..",
                "..#..###.#..",
                ".##......#..",
                "..#..###.#..",
                ".##......#..",
                "..#..###.#..",
                ".##......#..",
                "..########..",
                "............",
                "............"
            ),
            // 9: Attention Call (!)
            arrayOf(
                "............",
                ".....##.....",
                "....####....",
                "....####....",
                "....####....",
                ".....##.....",
                ".....##.....",
                "............",
                ".....##.....",
                "....####....",
                ".....##.....",
                "............"
            )
        )

        fun friendsPayloadLen(op: Int): Int = when (op and 0xFF) {
            0x00, 0x01 -> 15
            0x02 -> 6
            0x03, 0x06, 0x11, 0x20, 0x31, 0xF0, 0xF1 -> 4
            0x04, 0x07, 0x21, 0x30 -> 5
            0x05 -> 7
            0x10 -> 28
            else -> 0
        }

        fun create(
            modelId: String,
            romPath: String,
            savPath: String
        ): T7ColorCore? {
            val f = File(romPath)
            if (!f.isFile || f.length() < 0x8000L) return null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
            return createFromBytes(modelId, bytes, savPath)
        }

        fun createFromBytes(
            modelId: String,
            romBytes: ByteArray,
            savPath: String? = null
        ): T7ColorCore? {
            if (romBytes.size < 0x8000) return null
            val v0 = (romBytes[0x3FFC].toInt() and 0xFF) or (romBytes[0x3FFD].toInt() and 0xFF)
            val v1 = (romBytes[0x7FFC].toInt() and 0xFF) or (romBytes[0x7FFD].toInt() and 0xFF)
            val detectedFriends = (v0 == 0 && v1 != 0) ||
                romBytes.size >= 700_000 ||
                modelId.equals("friends", ignoreCase = true)
            val core = T7ColorCore(romBytes, detectedFriends, savPath?.takeIf { it.isNotBlank() })
            if (!savPath.isNullOrBlank()) {
                val sf = File(savPath)
                if (sf.isFile && sf.length() > 0L) {
                    runCatching {
                        val saved = sf.readBytes()
                        saved.copyInto(core.eeprom, 0, 0, minOf(saved.size, core.eeprom.size))
                    }
                }
            }
            core.reset()
            return core
        }
    }

    override val panelWidth: Int = 144
    override val panelHeight: Int = 128
    override val coreTag: String = if (isFriends) "t7-friends" else "t7-tamago"

    private val staticOff: Int = if (isFriends) 0x4000 else 0
    private val numBanks: Int = if (isFriends) {
        ((rom.size - 0x8000) / PAGE_SIZE).coerceIn(1, 32)
    } else {
        (rom.size / PAGE_SIZE).coerceIn(1, 32)
    }

    // Memory & I/O
    val ram = ByteArray(0x600)
    val dram = ByteArray(0x200)
    val io = ByteArray(0x100)
    val eeprom = ByteArray(0x10000) { 0xFF.toByte() }
    private var eepromDirty: Boolean = false

    var bank: Int = 0
    private var porta: Int = 0xFF
    private var portaLastRead: Int = 0xFF
    private var portb: Int = 0xFE
    private var buttonsMask: Int = 0
    private var iflags: Int = 0
    private var nmiflags: Int = 0
    private var lcdWDiv8: Int = 6
    private var lcdH: Int = 32
    private var cpuBudget: Int = 0

    // Clocks & dividers
    private var tblCtr: Int = 0
    private var tbhCtr: Int = 0
    private var c8kCtr: Int = 0
    private var c2kCtr: Int = 0
    private var fpCtr: Int = 0
    private var cpuCtr: Int = 0
    private var t0Ctr: Int = 0
    private var t1Ctr: Int = 0
    private var tblDiv: Int = TBL_TABLE[0]
    private var tbhDiv: Int = TBH_TABLE[0]
    private var t0Div: Int = 0
    private var t1Div: Int = 0
    private var cpuDiv: Int = 8

    // I2C EEPROM slave state
    private var i2cScl: Int = 0
    private var i2cSdaIn: Int = 0
    private var i2cOut: Int = 1
    private var i2cState: Int = I2C_IDLE
    private var i2cBit: Int = 0
    private var i2cShift: Int = 0
    private var i2cReading: Int = 0
    private var i2cNack: Int = 0
    private var i2cPtr: Int = 0
    private var i2cCount: Int = 0

    // Audio integrator (32 kHz internal -> 44.1 kHz output)
    private val sndRing = ShortArray(SND_BUF)
    private var sndW: Int = 0
    private var sndR: Int = 0
    private var sndPos: Int = 0
    private var tickNow: Long = 0L
    private var sndT: Long = 0L
    private var binEnd: Long = SND_BIN
    private var integ: Long = 0L
    private var dacLevel: Int = 0
    private var pendingPcm: ShortArray? = null

    // LCD 4-shade palette (respects user-selected pixel color)
    @Volatile
    private var paletteShades = buildPalette(0xFF1A2218.toInt(), 0xFFC8D0B8.toInt())

    // Friends <-> Friends live BUMP / RF link state
    @Volatile
    private var linkPeer: KotlinColorCore? = null
    private val bumpRxLock = Any()
    private val bumpRxFrames = ArrayDeque<ByteArray>()
    private var bumpActiveRx: ByteArray? = null
    private var bumpRxIdx: Int = 0
    private var bumpCooldownTicks: Long = 0L
    @Volatile
    private var bumpTouchHeld: Boolean = false

    val cpu = T7Cpu(::busRead, ::busWrite)

    private fun buildPalette(activeArgb: Int, bgArgb: Int): IntArray {
        val r0 = (bgArgb ushr 16) and 0xFF
        val g0 = (bgArgb ushr 8) and 0xFF
        val b0 = bgArgb and 0xFF
        val r3 = (activeArgb ushr 16) and 0xFF
        val g3 = (activeArgb ushr 8) and 0xFF
        val b3 = activeArgb and 0xFF
        fun lerp(t: Float): Int {
            val r = (r0 + (r3 - r0) * t).toInt().coerceIn(0, 255)
            val g = (g0 + (g3 - g0) * t).toInt().coerceIn(0, 255)
            val b = (b0 + (b3 - b0) * t).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return intArrayOf(
            lerp(0.0f),
            lerp(0.36f),
            lerp(0.68f),
            lerp(1.0f)
        )
    }

    override fun setLcdPalette(activeArgb: Int, bgArgb: Int) {
        paletteShades = buildPalette(activeArgb, bgArgb)
    }

    private fun bankOffset(b: Int): Int {
        if (!isFriends) return b * PAGE_SIZE
        return if (b == 0) 0x4000 else (b + 1) * PAGE_SIZE
    }

    private fun recalcClocks() {
        val tb = io[R_TIMBASE].toInt() and 0xFF
        val tc = io[R_TIMCTL].toInt() and 0xFF
        tblDiv = TBL_TABLE[(tb ushr 2) and 3]
        tbhDiv = TBH_TABLE[tb and 3]
        var d0 = T0A_TABLE[(tc ushr 5) and 7]
        if (d0 == 0) d0 = T0B_TABLE[(tc ushr 2) and 7]
        t0Div = d0
        t1Div = T1_TABLE[tc and 3]
        cpuDiv = CPU_DIV_TABLE[(io[R_CLKCTL].toInt() and 7)]
    }

    private fun wake(src: Int) {
        io[R_WAKEFL] = ((io[R_WAKEFL].toInt() and 0xFF) or src).toByte()
        if ((io[R_CLKCTL].toInt() and 7) == 7 && ((io[R_WAKEEN].toInt() and src) != 0)) {
            io[R_CLKCTL] = ((io[R_CLKCTL].toInt() and 0xF8) or 2).toByte()
            cpuDiv = 8
        }
    }

    // ---- Audio Integrator ----

    private fun sndIntegrate(t: Long) {
        if (t < sndT) return
        while (t >= binEnd) {
            integ += dacLevel.toLong() * (binEnd - sndT)
            val nextW = (sndW + 1) and (SND_BUF - 1)
            if (nextW != sndR) {
                sndRing[sndW] = (integ / SND_BIN).toInt().coerceIn(-32767, 32767).toShort()
                sndW = nextW
            }
            integ = 0L
            sndT = binEnd
            binEnd += SND_BIN
        }
        integ += dacLevel.toLong() * (t - sndT)
        sndT = t
    }

    private fun dacWrite() {
        sndIntegrate(tickNow)
        val s0 = io[0x60].toInt() // signed byte
        val s1 = io[0x62].toInt() // signed byte
        dacLevel = (s0 + s1) * 96
    }

    // ---- I2C 64 KiB EEPROM ----

    private fun i2cByteReceived() {
        val v = i2cShift and 0xFF
        when (i2cCount) {
            0 -> {
                if ((v and 0xFE) != 0xA0) {
                    i2cState = I2C_IDLE
                    i2cOut = 1
                    return
                }
                i2cReading = v and 1
            }
            1 -> i2cPtr = (v shl 8) and 0xFF00
            2 -> i2cPtr = (i2cPtr or v) and 0xFFFF
            else -> {
                val page = i2cPtr and 0xFFE0
                eeprom[i2cPtr] = v.toByte()
                eepromDirty = true
                i2cPtr = (page or ((i2cPtr + 1) and 0x1F)) and 0xFFFF
            }
        }
        i2cCount++
        i2cOut = 0 // ACK
        i2cState = I2C_RX_ACK
    }

    private fun i2cLoadTx() {
        i2cShift = eeprom[i2cPtr].toInt() and 0xFF
        i2cPtr = (i2cPtr + 1) and 0xFFFF
        i2cBit = 0
        i2cOut = (i2cShift ushr 7) and 1
        i2cState = I2C_TX
    }

    private fun i2cLines(scl: Int, sda: Int) {
        if (i2cScl != 0 && scl != 0 && sda != i2cSdaIn) {
            if (sda == 0) {
                i2cState = I2C_RX
                i2cBit = 0
                i2cShift = 0
                i2cCount = 0
                i2cOut = 1
            } else {
                i2cState = I2C_IDLE
                i2cOut = 1
            }
        } else if (i2cScl == 0 && scl != 0) {
            when (i2cState) {
                I2C_RX -> {
                    i2cShift = ((i2cShift shl 1) or (if (sda != 0) 1 else 0)) and 0xFF
                    i2cBit++
                }
                I2C_TX -> i2cBit++
                I2C_TX_ACK -> i2cNack = if (sda != 0) 1 else 0
            }
        } else if (i2cScl != 0 && scl == 0) {
            when (i2cState) {
                I2C_RX -> if (i2cBit == 8) i2cByteReceived()
                I2C_RX_ACK -> {
                    i2cOut = 1
                    if (i2cCount == 1 && i2cReading != 0) {
                        i2cLoadTx()
                    } else {
                        i2cState = I2C_RX
                        i2cBit = 0
                        i2cShift = 0
                    }
                }
                I2C_TX -> {
                    if (i2cBit >= 8) {
                        i2cOut = 1
                        i2cState = I2C_TX_ACK
                        i2cNack = 0
                    } else {
                        i2cOut = (i2cShift ushr (7 - i2cBit)) and 1
                    }
                }
                I2C_TX_ACK -> {
                    if (i2cNack != 0) {
                        i2cState = I2C_IDLE
                        i2cOut = 1
                    } else {
                        i2cLoadTx()
                    }
                }
            }
        }
        i2cScl = scl
        i2cSdaIn = sda
    }

    // ---- Friends Native BUMP / RF Transport ----

    private fun friendsBumpMode(): Int {
        if (!isFriends) return 0
        val main = ram[0x22].toInt() and 0xFF
        val sub = ram[0x24].toInt() and 0xFF
        val valid = when (main) {
            8 -> sub == 7 || sub == 8 || sub == 0x0C || sub == 0x0D || sub == 0x11 || sub == 0x12 || sub == 0x15
            9 -> sub == 5 || sub == 6 || sub == 0x10 || sub == 0x13
            else -> false
        }
        return if (valid && ((ram[0x12F].toInt() and 0x20) != 0)) sub else 0
    }

    private fun pollFriendsBump(pc: Int) {
        if (!isFriends || bank != 0) return
        val peer = linkPeer ?: return
        val mode = friendsBumpMode()
        if (mode == 0 || tickNow < bumpCooldownTicks) return

        val r164 = ram[0x164].toInt() and 0xFF
        val r169 = ram[0x169].toInt() and 0xFF
        // Native TX byte completion sites ($83FE / $84CD)
        if ((pc == 0x83FE || pc == 0x84CD) && (r164 and 1) != 0 && r169 == 1) {
            val phase = ram[0x166].toInt() and 0xFF
            // On checksum phase (0x20), seal & transmit the complete native RF frame from $0220 to peer!
            if (phase == 0x20 && (ram[0x220].toInt() and 0xFF) == 1) {
                val op = ram[0x221].toInt() and 0xFF
                val pLen = friendsPayloadLen(op)
                if (pLen in 2..28) {
                    val frame = ByteArray(pLen + 4)
                    frame[0] = 0xF0.toByte()
                    frame[1] = op.toByte()
                    frame[2] = pLen.toByte()
                    for (i in 0 until pLen) {
                        frame[3 + i] = ram[0x220 + i]
                    }
                    var sum = 0
                    for (i in 1 until pLen + 3) sum += frame[i].toInt() and 0xFF
                    frame[pLen + 3] = (sum and 0xFF).toByte()
                    peer.receiveNfcPayload(frame)
                }
            }
            // Complete native TX byte state transition (A5EA)
            ram[0xB1] = (ram[0xB1].toInt() and 0x20.inv()).toByte()
            ioWrite(0x71, ram[0xB1].toInt() and 0xFF)
            ioWrite(0x31, 0)
            ram[0x169] = 0x10
            ioWrite(0x3C, (io[0x3C].toInt() and 1.inv()) and 0xFF)
            ioWrite(0x74, 0x20)
            bumpCooldownTicks = tickNow + 4000L
            return
        }

        // Native RX byte delivery sites ($8524 initiator / $8259 responder)
        if ((pc == 0x8524 || pc == 0x8259) && (r164 and 2) != 0 && r169 == 0) {
            val phase = ram[0x166].toInt() and 0xFF
            var active = bumpActiveRx
            if (active == null) {
                if (phase != 1) return
                active = synchronized(bumpRxLock) {
                    if (bumpRxFrames.isNotEmpty()) bumpRxFrames.removeFirst() else null
                } ?: return
                bumpActiveRx = active
                bumpRxIdx = 0
            }
            val at = bumpRxIdx
            val expected = when {
                at == 0 -> 1
                at == 1 -> 2
                at == 2 -> 4
                at + 1 == active.size -> 16
                else -> 8
            }
            if (phase != expected) return

            // Deliver next RF byte to native parser (A6A0 -> A759)
            ram[0xB1] = (ram[0xB1].toInt() and 0x20.inv()).toByte()
            ioWrite(0x71, ram[0xB1].toInt() and 0xFF)
            ioWrite(0x31, (io[0x31].toInt() and 3.inv()) and 0xFF)
            ioWrite(0x74, 0x20)
            ram[0x168] = active[at]
            ram[0x169] = 8
            bumpRxIdx++
            if (bumpRxIdx >= active.size) {
                bumpActiveRx = null
                bumpRxIdx = 0
            }
            bumpCooldownTicks = tickNow + 4000L
        }
    }

    // ---- Memory Map & I/O ----

    private fun ioRead(r: Int): Int = when (r) {
        R_PADATA -> {
            portaLastRead = porta
            var v = porta
            if (isFriends && friendsBumpMode() != 0) v = v or 0x80
            v and 0xFF
        }
        R_PBDATA -> ((portb and 0xFE) or ((portb and 1) and i2cOut)) and 0xFF
        R_PCDATA -> 0xFF
        R_INTCTLLO -> iflags and 0xFF
        R_INTCTLMI -> (iflags ushr 8) and 0xFF
        R_NMICTL -> ((io[R_NMICTL].toInt() and 0x80) or nmiflags) and 0xFF
        R_LVCTL -> io[R_LVCTL].toInt() and 0x83
        else -> io[r].toInt() and 0xFF
    }

    private fun ioWrite(r: Int, vIn: Int) {
        var v = vIn and 0xFF
        when (r) {
            R_BANK -> if (v < numBanks) bank = v
            R_PBDATA -> {
                portb = v
                i2cLines((v ushr 1) and 1, v and 1)
            }
            R_INTCLRLO -> iflags = iflags and v.inv()
            R_INTCLRMI -> iflags = iflags and (v shl 8).inv()
            R_IFFPCLR -> iflags = iflags and (1 shl 0).inv()
            R_IF8KCLR -> iflags = iflags and (1 shl 3).inv()
            R_IF2KCLR -> iflags = iflags and (1 shl 4).inv()
            R_IFTM0CLR -> iflags = iflags and (1 shl 7).inv()
            R_IFTBLCLR -> iflags = iflags and (1 shl 10).inv()
            R_IFTBHCLR -> iflags = iflags and (1 shl 11).inv()
            R_IFTM1CLR -> iflags = iflags and (1 shl 13).inv()
            R_LCDSEG -> lcdWDiv8 = (v + 1) and 0xFF
            R_LCDCOM -> lcdH = (v + 1) and 0xFF
            R_NMICTL -> nmiflags = nmiflags and v
            R_WAKEFL -> v = (io[R_WAKEFL].toInt() and 0xFF) and v.inv()
        }
        io[r] = v.toByte()
        if (r == 0x60 || r == 0x62) dacWrite()
        if (r == R_TIMBASE || r == R_TIMCTL || r == R_CLKCTL) {
            recalcClocks()
            if (cpuDiv == 0 && ((io[R_WAKEFL].toInt() and io[R_WAKEEN].toInt()) != 0)) {
                io[R_CLKCTL] = ((io[R_CLKCTL].toInt() and 0xF8) or 2).toByte()
                cpuDiv = 8
            }
        }
    }

    private fun busRead(addr: Int): Int {
        val a = addr and 0xFFFF
        return when {
            a < 0x1000 -> ram[a % 0x600].toInt() and 0xFF
            a < 0x3000 -> dram[a and 0x1FF].toInt() and 0xFF
            a < 0x4000 -> ioRead(a and 0xFF)
            a < 0xC000 -> {
                val off = bankOffset(bank) + (a - 0x4000)
                if (off in rom.indices) rom[off].toInt() and 0xFF else 0xFF
            }
            else -> {
                val off = staticOff + (a - 0xC000)
                if (off in rom.indices) rom[off].toInt() and 0xFF else 0xFF
            }
        }
    }

    private fun busWrite(addr: Int, v: Int) {
        val a = addr and 0xFFFF
        when {
            a < 0x1000 -> ram[a % 0x600] = v.toByte()
            a < 0x3000 -> dram[a and 0x1FF] = v.toByte()
            a < 0x4000 -> ioWrite(a and 0xFF, v)
        }
    }

    // ---- Hardware Timers & Execution ----

    private fun countT1(n: Int) {
        val cur = (io[R_TM1LO].toInt() and 0xFF) or ((io[R_TM1HI].toInt() and 0xFF) shl 8)
        val sum = cur + n
        val ovf = sum ushr 16
        val nv = sum and 0xFFFF
        io[R_TM1LO] = nv.toByte()
        io[R_TM1HI] = (nv ushr 8).toByte()
        if (ovf != 0) {
            iflags = iflags or (1 shl 13)
            wake(WAKE_T1)
            val nmiCtl = io[R_NMICTL].toInt() and 0xFF
            if ((nmiCtl and 0x80) != 0) {
                nmiflags = nmiflags or 2
                if ((nmiCtl and 2) != 0) cpu.nmi(0xFFFA)
            }
        }
    }

    private fun countT0(n: Int) {
        val cur = (io[R_TM0LO].toInt() and 0xFF) or ((io[R_TM0HI].toInt() and 0xFF) shl 8)
        val sum = cur + n
        val ovf = sum ushr 16
        val nv = sum and 0xFFFF
        io[R_TM0LO] = nv.toByte()
        io[R_TM0HI] = (nv ushr 8).toByte()
        if (ovf != 0) {
            iflags = iflags or (1 shl 7)
            wake(WAKE_T0)
            if ((io[R_TIMCTL].toInt() and 3) == 3) countT1(ovf)
        }
    }

    private fun hwStep(g: Int) {
        val stepStart = tickNow
        var t0 = 0
        var t1 = 0
        val fpPeriod = (FCPU / 60L).toInt()

        tblCtr += g
        tbhCtr += g
        c8kCtr += g
        c2kCtr += g
        if (fpCtr < fpPeriod) fpCtr += g
        if (t0Div > 0) t0Ctr += g
        if (t1Div > 0) t1Ctr += g

        val tc = io[R_TIMCTL].toInt() and 0xFF
        while (tblCtr >= tblDiv && tblDiv > 0) {
            tblCtr -= tblDiv
            iflags = iflags or (1 shl 10)
            if (((tc ushr 2) and 7) == 1) t0++
            wake(WAKE_TBL)
        }
        while (tbhCtr >= tbhDiv && tbhDiv > 0) {
            tbhCtr -= tbhDiv
            iflags = iflags or (1 shl 11)
            if (((tc ushr 2) and 7) == 2) t0++
            wake(WAKE_TBH)
        }
        if (c2kCtr >= 2048) { c2kCtr = c2kCtr and 2047; iflags = iflags or (1 shl 4) }
        if (c8kCtr >= 8192) { c8kCtr = c8kCtr and 8191; iflags = iflags or (1 shl 3) }
        if (fpCtr >= fpPeriod) iflags = iflags or (1 shl 0)

        if (t0Div > 0 && t0Ctr >= t0Div) {
            t0 += t0Ctr / t0Div
            t0Ctr %= t0Div
        }
        if (t0 > 0) countT0(t0)
        if (t1Div > 0 && t1Ctr >= t1Div) {
            t1 = t1Ctr / t1Div
            t1Ctr %= t1Div
        }
        if (t1 > 0) countT1(t1)

        val mask = (io[R_INTCTLLO].toInt() and 0xFF) or ((io[R_INTCTLMI].toInt() and 0xFF) shl 8)
        val pending = mask and iflags
        if (pending != 0) {
            for (i in IRQ_BITS.indices) {
                if ((pending and IRQ_BITS[i]) != 0) {
                    cpu.irq(IRQ_VECS[i])
                }
            }
        }

        if (portaLastRead != porta) wake(WAKE_KEY)

        if (cpuDiv > 0) {
            var used = 0L
            cpuCtr += g
            cpuBudget += cpuCtr / cpuDiv
            cpuCtr %= cpuDiv
            while (cpuBudget > 0) {
                if (isFriends && linkPeer != null) {
                    pollFriendsBump(cpu.pc)
                }
                val c = cpu.step()
                cpuBudget -= c
                used += c.toLong() * cpuDiv.toLong()
                tickNow = stepStart + if (used < g.toLong()) used else g.toLong()
            }
        }
        tickNow = stepStart + g.toLong()
        sndIntegrate(tickNow)
    }

    private fun idleGran(left: Long): Int {
        if (cpuDiv > 0) return if (left < GRAN.toLong()) left.toInt() else GRAN
        var g = 1 shl 20
        val dTbl = tblDiv - tblCtr
        if (dTbl in 1 until g) g = dTbl
        val dTbh = tbhDiv - tbhCtr
        if (dTbh in 1 until g) g = dTbh
        if (t0Div > 0) {
            val v = (io[R_TM0LO].toInt() and 0xFF) or ((io[R_TM0HI].toInt() and 0xFF) shl 8)
            val toOvf = (0x10000L - v.toLong()) * t0Div.toLong() - t0Ctr.toLong()
            if (toOvf in 1 until g.toLong()) g = toOvf.toInt()
        }
        if (t1Div > 0) {
            val v = (io[R_TM1LO].toInt() and 0xFF) or ((io[R_TM1HI].toInt() and 0xFF) shl 8)
            val toOvf = (0x10000L - v.toLong()) * t1Div.toLong() - t1Ctr.toLong()
            if (toOvf in 1 until g.toLong()) g = toOvf.toInt()
        }
        if (portaLastRead != porta) g = GRAN
        if (g < GRAN) g = GRAN
        if (g.toLong() > left) g = left.toInt()
        return g
    }

    // ---- Rendering (48x31 4-shade LCD + 10 icons into 144x128 ARGB8888) ----

    private fun renderFrame(outPixels: IntArray) {
        if (outPixels.size < panelWidth * panelHeight) return
        val pal = paletteShades
        val bg = pal[0]
        val ink = pal[3]
        val ghost = pal[1]
        for (i in 0 until panelWidth * panelHeight) outPixels[i] = bg

        // Center 48x31 dot matrix at 3x3 integer scale -> 144x93 starting at y = 18
        val matTop = 18
        for (y in 0 until 31) {
            val row = if (y < 16) 16 + y else 31 - y
            val pyBase = matTop + y * 3
            for (x in 0 until 48) {
                val p = row * 48 + x
                val shade = ((dram[p ushr 2].toInt() and 0xFF) ushr ((3 - (p and 3)) * 2)) and 3
                val col = pal[shade]
                val pxBase = x * 3
                for (dy in 0 until 3) {
                    val rowOff = (pyBase + dy) * panelWidth + pxBase
                    outPixels[rowOff] = col
                    outPixels[rowOff + 1] = col
                    outPixels[rowOff + 2] = col
                }
            }
        }

        // Render 10 icons (row 0, dots 19..28): 5 top (y=3..14), 5 bottom (y=113..124)
        for (i in 0 until 10) {
            val p = 19 + i
            val active = (((dram[p ushr 2].toInt() and 0xFF) ushr ((3 - (p and 3)) * 2)) and 3) != 0
            val col = if (active) ink else ghost
            val slot = i % 5
            val ix = 8 + slot * 29
            val iy = if (i < 5) 3 else 113
            val glyph = ICON_GLYPHS[i]
            for (gy in 0 until 12) {
                val line = glyph[gy]
                val rowOff = (iy + gy) * panelWidth + ix
                for (gx in 0 until 12) {
                    if (line[gx] == '#') {
                        outPixels[rowOff + gx] = col
                    }
                }
            }
        }
    }

    private fun resampleAudio(numOutSamples: Int): ShortArray {
        val out = ShortArray(numOutSamples)
        val step = ((SND_RATE.toLong() shl 16) / OUT_AUDIO_RATE.toLong()).toInt()
        for (i in 0 until numOutSamples) {
            var acc = 0
            var cnt = 0
            sndPos += step
            while (sndPos >= 65536) {
                sndPos -= 65536
                if (sndR != sndW) {
                    acc += sndRing[sndR].toInt()
                    sndR = (sndR + 1) and (SND_BUF - 1)
                }
                cnt++
            }
            out[i] = if (cnt > 0) (acc / cnt).toShort() else 0
        }
        while (((sndW - sndR) and (SND_BUF - 1)) > SND_BUF / 2) {
            sndR = (sndR + 1) and (SND_BUF - 1)
        }
        return out
    }

    // ---- KotlinColorCore Interface ----

    override fun reset() {
        ram.fill(0)
        dram.fill(0)
        io.fill(0)
        bank = 0
        porta = 0xFF
        portaLastRead = 0xFF
        portb = 0xFE
        iflags = 0
        nmiflags = 0
        lcdWDiv8 = 6
        lcdH = 32
        cpuBudget = 0
        tblCtr = 0; tbhCtr = 0; c8kCtr = 0; c2kCtr = 0
        fpCtr = 0; cpuCtr = 0; t0Ctr = 0; t1Ctr = 0
        i2cScl = 0; i2cSdaIn = 0; i2cOut = 1; i2cState = I2C_IDLE
        i2cBit = 0; i2cShift = 0; i2cReading = 0; i2cNack = 0; i2cPtr = 0; i2cCount = 0
        sndW = 0; sndR = 0; sndPos = 0
        tickNow = 0L; sndT = 0L; binEnd = SND_BIN; integ = 0L; dacLevel = 0
        pendingPcm = null
        synchronized(bumpRxLock) { bumpRxFrames.clear() }
        bumpActiveRx = null
        bumpRxIdx = 0
        bumpCooldownTicks = 0L
        io[R_CLKCTL] = 2 // Fosc/8
        recalcClocks()
        cpu.reset()
        setButtons(buttonsMask)
    }

    private fun setButtons(mask: Int) {
        buttonsMask = mask and 7
        var pa = 0xFF
        if ((buttonsMask and 1) != 0) pa = pa and 1.inv()
        if ((buttonsMask and 2) != 0) pa = pa and 2.inv()
        if ((buttonsMask and 4) != 0) pa = pa and 4.inv()
        porta = pa
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        setButtons(btnMask)
        val mult = rtcMult.coerceIn(1, 4)
        var ticks = (FCPU / 60L) * mult.toLong()
        while (ticks > 0L) {
            val g = idleGran(ticks)
            hwStep(g)
            ticks -= g.toLong()
        }
        renderFrame(outPixels)
        pendingPcm = resampleAudio(OUT_AUDIO_RATE / 60)
        return ByteArray(0)
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int>? {
        val out = pendingPcm ?: return null
        pendingPcm = null
        return out to OUT_AUDIO_RATE
    }

    override fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {
        val base = if (isFriends) 0x0136 else 0x0396
        if (base + 2 < ram.size) {
            ram[base] = (second % 60).toByte()
            ram[base + 1] = (minute % 60).toByte()
            ram[base + 2] = (hour24 % 24).toByte()
        }
    }

    override fun setNfcTouch(on: Boolean) {
        bumpTouchHeld = on
        if (on && isFriends) {
            bumpCooldownTicks = 0L
        }
    }

    override fun setLinkPeer(peer: KotlinColorCore?) {
        linkPeer = peer
        if (peer == null) {
            synchronized(bumpRxLock) { bumpRxFrames.clear() }
            bumpActiveRx = null
            bumpRxIdx = 0
        }
    }

    override fun receiveNfcPayload(data: ByteArray) {
        if (!isFriends || data.isEmpty()) return
        synchronized(bumpRxLock) {
            if (bumpRxFrames.size < 16) {
                bumpRxFrames.addLast(data.copyOf())
            }
        }
    }

    override fun exportStateBytes(): ByteArray? = runCatching {
        val baos = ByteArrayOutputStream(72 * 1024)
        val out = DataOutputStream(baos)
        out.write(STATE_MAGIC)
        out.writeBoolean(isFriends)
        out.writeInt(cpu.a); out.writeInt(cpu.x); out.writeInt(cpu.y)
        out.writeInt(cpu.s); out.writeInt(cpu.p); out.writeInt(cpu.pc)
        out.write(ram)
        out.write(dram)
        out.write(io)
        out.write(eeprom)
        out.writeInt(bank); out.writeInt(porta); out.writeInt(portaLastRead); out.writeInt(portb)
        out.writeInt(iflags); out.writeInt(nmiflags); out.writeInt(lcdWDiv8); out.writeInt(lcdH)
        out.writeInt(cpuBudget)
        out.writeInt(tblCtr); out.writeInt(tbhCtr); out.writeInt(c8kCtr); out.writeInt(c2kCtr)
        out.writeInt(fpCtr); out.writeInt(cpuCtr); out.writeInt(t0Ctr); out.writeInt(t1Ctr)
        out.writeInt(i2cScl); out.writeInt(i2cSdaIn); out.writeInt(i2cOut); out.writeInt(i2cState)
        out.writeInt(i2cBit); out.writeInt(i2cShift); out.writeInt(i2cReading); out.writeInt(i2cNack)
        out.writeInt(i2cPtr); out.writeInt(i2cCount)
        out.flush()
        baos.toByteArray()
    }.getOrNull()

    override fun importStateBytes(stateBytes: ByteArray): Boolean = runCatching {
        val inp = DataInputStream(ByteArrayInputStream(stateBytes))
        val magic = ByteArray(STATE_MAGIC.size)
        inp.readFully(magic)
        if (!magic.contentEquals(STATE_MAGIC)) return false
        val savedFriends = inp.readBoolean()
        if (savedFriends != isFriends) return false
        cpu.a = inp.readInt(); cpu.x = inp.readInt(); cpu.y = inp.readInt()
        cpu.s = inp.readInt(); cpu.p = inp.readInt(); cpu.pc = inp.readInt()
        inp.readFully(ram)
        inp.readFully(dram)
        inp.readFully(io)
        inp.readFully(eeprom)
        bank = inp.readInt().coerceIn(0, numBanks - 1)
        porta = inp.readInt(); portaLastRead = inp.readInt(); portb = inp.readInt()
        iflags = inp.readInt(); nmiflags = inp.readInt(); lcdWDiv8 = inp.readInt(); lcdH = inp.readInt()
        cpuBudget = inp.readInt()
        tblCtr = inp.readInt(); tbhCtr = inp.readInt(); c8kCtr = inp.readInt(); c2kCtr = inp.readInt()
        fpCtr = inp.readInt(); cpuCtr = inp.readInt(); t0Ctr = inp.readInt(); t1Ctr = inp.readInt()
        i2cScl = inp.readInt(); i2cSdaIn = inp.readInt(); i2cOut = inp.readInt(); i2cState = inp.readInt()
        i2cBit = inp.readInt(); i2cShift = inp.readInt(); i2cReading = inp.readInt(); i2cNack = inp.readInt()
        i2cPtr = inp.readInt(); i2cCount = inp.readInt()
        recalcClocks()
        true
    }.getOrDefault(false)

    override fun flushSave(savPath: String?): Boolean {
        val targetPath = savPath?.takeIf { it.isNotBlank() } ?: defaultSavPath ?: return false
        if (!eepromDirty && File(targetPath).isFile) return true
        return runCatching {
            val target = File(targetPath)
            target.parentFile?.mkdirs()
            val tmp = File("${target.absolutePath}.tmp")
            tmp.writeBytes(eeprom)
            if (!tmp.renameTo(target)) {
                target.writeBytes(eeprom)
                tmp.delete()
            }
            eepromDirty = false
            true
        }.getOrDefault(false)
    }

    override fun destroy() {
        setLinkPeer(null)
        flushSave(null)
    }
}
