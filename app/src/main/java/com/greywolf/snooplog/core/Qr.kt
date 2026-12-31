package com.greywolf.snooplog.core

/**
 * A small QR code encoder (byte mode, versions 1-40, error correction M), so the watch can show the viewer link
 * without any library. Follows the structure of Project Nayuki's QR Code generator (MIT License).
 * Unit-tested by decoding its output (see QrTest + tools/qr_decode_check.py).
 */
class Qr private constructor(val version: Int) {
    val size = version * 4 + 17
    private val modules = Array(size) { BooleanArray(size) }
    private val isFunction = Array(size) { BooleanArray(size) }
    var mask = 0; private set

    /** true = dark module. */
    operator fun get(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && modules[y][x]

    companion object {
        private const val ECL = 1        // index of M in the tables (L, M, Q, H)
        private const val ECL_FORMAT = 0 // M's format bits

        private val ECC_PER_BLOCK = arrayOf(
            intArrayOf(-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28),
        )
        private val NUM_BLOCKS = arrayOf(
            intArrayOf(-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25),
            intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49),
        )

        fun encode(text: String): Qr {
            val data = text.toByteArray(Charsets.UTF_8)
            var ver = 1
            while (true) {
                require(ver <= 40) { "text too long for a QR code" }
                val ccBits = if (ver <= 9) 8 else 16
                if (4 + ccBits + data.size * 8 <= numDataCodewords(ver) * 8) break
                ver++
            }
            val bits = ArrayList<Boolean>()
            fun put(v: Int, n: Int) { for (i in n - 1 downTo 0) bits += ((v ushr i) and 1) != 0 }
            put(4, 4)
            put(data.size, if (ver <= 9) 8 else 16)
            for (b in data) put(b.toInt() and 0xFF, 8)
            val cap = numDataCodewords(ver) * 8
            put(0, minOf(4, cap - bits.size))
            put(0, (8 - bits.size % 8) % 8)
            var pad = 0xEC
            while (bits.size < cap) { put(pad, 8); pad = pad xor 0xEC xor 0x11 }
            val codewords = IntArray(bits.size / 8) { i -> (0 until 8).fold(0) { acc, j -> (acc shl 1) or (if (bits[i * 8 + j]) 1 else 0) } }
            return Qr(ver).apply { build(codewords) }
        }

        private fun numRawDataModules(ver: Int): Int {
            var result = (16 * ver + 128) * ver + 64
            if (ver >= 2) {
                val numAlign = ver / 7 + 2
                result -= (25 * numAlign - 10) * numAlign - 55
                if (ver >= 7) result -= 36
            }
            return result
        }

        private fun numDataCodewords(ver: Int): Int =
            numRawDataModules(ver) / 8 - ECC_PER_BLOCK[ECL][ver] * NUM_BLOCKS[ECL][ver]

        private fun gfMul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor (((y ushr i) and 1) * x)
            }
            return z and 0xFF
        }

        private fun rsDivisor(degree: Int): IntArray {
            val result = IntArray(degree); result[degree - 1] = 1
            var root = 1
            for (i in 0 until degree) {
                for (j in result.indices) {
                    result[j] = gfMul(result[j], root)
                    if (j + 1 < result.size) result[j] = result[j] xor result[j + 1]
                }
                root = gfMul(root, 0x02)
            }
            return result
        }

        private fun rsRemainder(data: IntArray, divisor: IntArray): IntArray {
            val result = IntArray(divisor.size)
            for (b in data) {
                val factor = b xor result[0]
                System.arraycopy(result, 1, result, 0, result.size - 1)
                result[result.size - 1] = 0
                for (i in result.indices) result[i] = result[i] xor gfMul(divisor[i], factor)
            }
            return result
        }
    }

    private fun build(data: IntArray) {
        drawFunctionPatterns()
        drawCodewords(addEccAndInterleave(data))
        var best = 0; var bestPenalty = Int.MAX_VALUE
        for (m in 0 until 8) {
            applyMask(m); drawFormatBits(m)
            val p = penalty()
            if (p < bestPenalty) { best = m; bestPenalty = p }
            applyMask(m)
        }
        mask = best
        applyMask(best); drawFormatBits(best)
    }

    private fun setFunction(x: Int, y: Int, dark: Boolean) { modules[y][x] = dark; isFunction[y][x] = true }

    private fun drawFunctionPatterns() {
        for (i in 0 until size) { setFunction(6, i, i % 2 == 0); setFunction(i, 6, i % 2 == 0) }
        drawFinder(3, 3); drawFinder(size - 4, 3); drawFinder(3, size - 4)
        val pos = alignmentPositions()
        val n = pos.size
        for (i in 0 until n) for (j in 0 until n) {
            if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue
            for (dy in -2..2) for (dx in -2..2) setFunction(pos[i] + dx, pos[j] + dy, maxOf(Math.abs(dx), Math.abs(dy)) != 1)
        }
        drawFormatBits(0)
        drawVersion()
    }

    private fun drawFinder(x: Int, y: Int) {
        for (dy in -4..4) for (dx in -4..4) {
            val d = maxOf(Math.abs(dx), Math.abs(dy)); val xx = x + dx; val yy = y + dy
            if (xx in 0 until size && yy in 0 until size) setFunction(xx, yy, d != 2 && d != 4)
        }
    }

    private fun alignmentPositions(): IntArray {
        if (version == 1) return IntArray(0)
        val numAlign = version / 7 + 2
        val step = if (version == 32) 26 else (version * 4 + numAlign * 2 + 1) / (numAlign * 2 - 2) * 2
        val result = IntArray(numAlign); result[0] = 6
        var p = size - 7
        for (i in numAlign - 1 downTo 1) { result[i] = p; p -= step }
        return result
    }

    private fun bit(x: Int, i: Int) = ((x ushr i) and 1) != 0

    private fun drawFormatBits(mask: Int) {
        val data = (ECL_FORMAT shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        val bits = ((data shl 10) or rem) xor 0x5412
        for (i in 0..5) setFunction(8, i, bit(bits, i))
        setFunction(8, 7, bit(bits, 6)); setFunction(8, 8, bit(bits, 7)); setFunction(7, 8, bit(bits, 8))
        for (i in 9 until 15) setFunction(14 - i, 8, bit(bits, i))
        for (i in 0 until 8) setFunction(size - 1 - i, 8, bit(bits, i))
        for (i in 8 until 15) setFunction(8, size - 15 + i, bit(bits, i))
        setFunction(8, size - 8, true)
    }

    private fun drawVersion() {
        if (version < 7) return
        var rem = version
        repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
        val bits = (version shl 12) or rem
        for (i in 0 until 18) {
            val b = bit(bits, i); val a = size - 11 + i % 3; val c = i / 3
            setFunction(a, c, b); setFunction(c, a, b)
        }
    }

    private fun addEccAndInterleave(data: IntArray): IntArray {
        val numBlocks = NUM_BLOCKS[ECL][version]
        val eccLen = ECC_PER_BLOCK[ECL][version]
        val rawCodewords = numRawDataModules(version) / 8
        val numShort = numBlocks - rawCodewords % numBlocks
        val shortLen = rawCodewords / numBlocks
        val div = rsDivisor(eccLen)
        val blocks = ArrayList<IntArray>()
        var k = 0
        for (i in 0 until numBlocks) {
            val len = shortLen - eccLen + (if (i < numShort) 0 else 1)
            val dat = data.copyOfRange(k, k + len); k += len
            val ecc = rsRemainder(dat, div)
            val block = IntArray(shortLen + 1)
            System.arraycopy(dat, 0, block, 0, dat.size)
            // short blocks keep a placeholder byte at index len, skipped when interleaving
            System.arraycopy(ecc, 0, block, shortLen + 1 - eccLen, eccLen)
            blocks += block
        }
        val result = ArrayList<Int>()
        for (i in 0 until shortLen + 1) for (j in 0 until numBlocks) {
            if (i != shortLen - eccLen || j >= numShort) result += blocks[j][i]
        }
        return result.toIntArray()
    }

    private fun drawCodewords(data: IntArray) {
        var i = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) for (j in 0..1) {
                val x = right - j
                val upward = ((right + 1) and 2) == 0
                val y = if (upward) size - 1 - vert else vert
                if (!isFunction[y][x] && i < data.size * 8) {
                    modules[y][x] = bit(data[i ushr 3], 7 - (i and 7)); i++
                }
            }
            right -= 2
        }
    }

    private fun applyMask(m: Int) {
        for (y in 0 until size) for (x in 0 until size) {
            val invert = when (m) {
                0 -> (x + y) % 2 == 0
                1 -> y % 2 == 0
                2 -> x % 3 == 0
                3 -> (x + y) % 3 == 0
                4 -> (x / 3 + y / 2) % 2 == 0
                5 -> x * y % 2 + x * y % 3 == 0
                6 -> (x * y % 2 + x * y % 3) % 2 == 0
                else -> ((x + y) % 2 + x * y % 3) % 2 == 0
            }
            if (invert && !isFunction[y][x]) modules[y][x] = !modules[y][x]
        }
    }

    /** Rules 1, 2 and 4 of the standard's mask penalty (rule 3 only fine-tunes; any mask decodes). */
    private fun penalty(): Int {
        var p = 0
        for (pass in 0..1) for (a in 0 until size) {
            var run = 1
            for (b in 1 until size) {
                val cur = if (pass == 0) modules[a][b] else modules[b][a]
                val prev = if (pass == 0) modules[a][b - 1] else modules[b - 1][a]
                if (cur == prev) { run++; if (run == 5) p += 3 else if (run > 5) p++ } else run = 1
            }
        }
        for (y in 0 until size - 1) for (x in 0 until size - 1) {
            val c = modules[y][x]
            if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) p += 3
        }
        var dark = 0
        for (row in modules) for (c in row) if (c) dark++
        val total = size * size
        val k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1
        p += k * 10
        return p
    }

    /** Rows of '#' (dark) and '.' (light), for tests and debugging. */
    fun toText(): String = (0 until size).joinToString("\n") { y -> (0 until size).joinToString("") { x -> if (modules[y][x]) "#" else "." } }
}
