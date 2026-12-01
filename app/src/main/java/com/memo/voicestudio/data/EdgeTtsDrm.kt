package com.memo.voicestudio.data

import java.util.Locale

/**
 * Port of edge_tts/drm.py (Sec-MS-GEC v2 token generation).
 * 32-bit unsigned arithmetic: Kotlin Int wraps mod 2^32, exactly like
 * Python's "& 0xFFFFFFFF" masking. All ">>" shifts on possibly-negative
 * Ints use ushr (logical shift), matching Python's >> on non-negative ints.
 */
object EdgeTtsDrm {
    const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    const val WIN_EPOCH = 11644473600.0

    private fun u32(v: Long): Int = v.toInt()

    private val SHA256_INITIAL = intArrayOf(
        u32(0x6A09E667), u32(0xBB67AE85), u32(0x3C6EF372), u32(0xA54FF53A),
        u32(0x510E527F), u32(0x9B05688C), u32(0x1F83D9AB), u32(0x5BE0CD19)
    )
    private val SHA256_STATE = intArrayOf(
        u32(0xFD9FBEA2), u32(0x91243CE7), u32(0xBE499094), u32(0xCD2E1E0A),
        u32(0x6C006F49), u32(0x04BD35AB), u32(0xFEB0A7E4), u32(0x03EFFBD2)
    )
    private val SHA256_SCHEDULE = intArrayOf(
        u32(0xEB24BF9E), u32(0x1558691F), u32(0xA0C09EE2), u32(0x0CFA32BA),
        u32(0xA622EE8C), u32(0xD1DD9491), u32(0xC0DD25A0), u32(0xF9E70AB6),
        u32(0xF0C31573), u32(0x7058CE4E), u32(0x7188E606), u32(0x00E5AB33),
        u32(0xD258B060), u32(0x72766564)
    )
    private val SHA256_ROUND_CONSTANTS = intArrayOf(
        u32(0x428A2F98), u32(0x71374491), u32(0xB5C0FBCF), u32(0xE9B5DBA5),
        u32(0x3956C25B), u32(0x59F111F1), u32(0x923F82A4), u32(0xAB1C5ED5),
        u32(0xD807AA98), u32(0x12835B01), u32(0x243185BE), u32(0x550C7DC3),
        u32(0x72BE5D74), u32(0x80DEB1FE), u32(0x9BDC06A7), u32(0xC19BF174),
        u32(0xE49B69C1), u32(0xEFBE4786), u32(0x0FC19DC6), u32(0x240CA1CC),
        u32(0x2DE92C6F), u32(0x4A7484AA), u32(0x5CB0A9DC), u32(0x76F988DA),
        u32(0x983E5152), u32(0xA831C66D), u32(0xB00327C8), u32(0xBF597FC7),
        u32(0xC6E00BF3), u32(0xD5A79147), u32(0x06CA6351), u32(0x14292967),
        u32(0x27B70A85), u32(0x2E1B2138), u32(0x4D2C6DFC), u32(0x53380D13),
        u32(0x650A7354), u32(0x766A0ABB), u32(0x81C2C92E), u32(0x92722C85),
        u32(0xA2BFE8A1), u32(0xA81A664B), u32(0xC24B8B70), u32(0xC76C51A3),
        u32(0xD192E819), u32(0xD6990624), u32(0xF40E3585), u32(0x106AA070),
        u32(0x19A4C116), u32(0x1E376C08), u32(0x2748774C), u32(0x34B0BCB5),
        u32(0x391C0CB3), u32(0x4ED8AA4A), u32(0x5B9CCA4F), u32(0x682E6FF3),
        u32(0x748F82EE), u32(0x78A5636F), u32(0x84C87814), u32(0x8CC70208),
        u32(0x90BEFFFA), u32(0xA4506CEB), u32(0xBEF9A3F7), u32(0xC67178F2)
    )
    private val SHA256_ADJUSTMENT = u32(0xC9DC06A7)
    private val SHA256_BLOCK_CONSTANTS: IntArray =
        SHA256_ROUND_CONSTANTS.copyOfRange(0, 14) +
            intArrayOf(SHA256_ADJUSTMENT) +
            SHA256_ROUND_CONSTANTS.copyOfRange(15, 64)
    private val SHA256_SIGMA0_ADJUSTMENT = u32(0x059C0B80)
    private val SHA256_SIGMA1_ADJUSTMENT = u32(0x000B92C0)

    private val CS64_COEFFICIENTS = arrayOf(
        u32(0xE82E91B1) to u32(0xB32700D0),
        u32(0x44DE24C6) to u32(0x88DFF51D),
        u32(0x3BEB65BC) to u32(0x29514038),
        u32(0xC89C5933) to u32(0xB328CBDF),
        u32(0x8D1EC211) to u32(0xD405B4D5),
        u32(0x314EF5D5) to u32(0x26E55F3C),
        u32(0xE92491B1) to u32(0x607801C6),
        u32(0xF0A5B9D5) to u32(0x82B2C1FB),
        u32(0x06064CF3) to u32(0xFA51A3DA),
        u32(0xDA79FA60) to u32(0x207CC464),
        u32(0xBED20560) to u32(0x3C3C74F3),
        u32(0x89F9C9F8) to u32(0xD2D14B61),
        u32(0x35FA38C6) to u32(0xBB04A2C1),
        u32(0xCB49E3C6) to u32(0xC5626167)
    )
    private val CS64_FACTOR = u32(0x82893933)
    private val CS64_ADJUSTMENT0 = u32(0xF2F90B1A)
    private val CS64_ADJUSTMENT1 = u32(0x0B1A0000)

    private fun rol16(value: Int): Int = (value shl 16) or (value ushr 16)

    private fun rotr(value: Int, bits: Int): Int = (value ushr bits) or (value shl (32 - bits))

    private fun wordsLe4Even(data: ByteArray): List<Int> {
        val pad = ((-data.size) % 4 + 4) % 4
        val padded = data + ByteArray(pad)
        val words = mutableListOf<Int>()
        var i = 0
        while (i < padded.size) {
            words.add(
                (padded[i].toInt() and 0xFF) or
                    ((padded[i + 1].toInt() and 0xFF) shl 8) or
                    ((padded[i + 2].toInt() and 0xFF) shl 16) or
                    ((padded[i + 3].toInt() and 0xFF) shl 24)
            )
            i += 4
        }
        if (words.size % 2 == 1) words.add(0)
        return words
    }

    private fun sigma0(value: Int): Int =
        (value ushr 7) xor (value shl 25) xor (value ushr 18) xor (value shl 14) xor (value ushr 3)

    private fun sigma1(value: Int): Int =
        (value ushr 17) xor (value shl 15) xor (value ushr 19) xor (value shl 13) xor (value ushr 10)

    /** Standard SHA-256 compression rounds (the lib's 8-at-a-time unrolled loop
     *  is only an optimisation of this). `firstRound == 14` uses the BLOCK
     *  constants, exactly like the lib's _sha256_rounds(..., first_round=14). */
    private fun sha256Rounds(state: IntArray, words: List<Int>, firstRound: Int = 0): IntArray {
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        var e = state[4]
        var f = state[5]
        var g = state[6]
        var h = state[7]
        val constants = if (firstRound == 14) SHA256_BLOCK_CONSTANTS else SHA256_ROUND_CONSTANTS
        for (index in firstRound until 64) {
            val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
            val ch = g xor (e and (f xor g))
            val t1 = h + s1 + ch + constants[index] + words[index]
            val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
            val maj = (a and b) or (c and (a or b))
            val t2 = s0 + maj
            h = g
            g = f
            f = e
            e = d + t1
            d = c
            c = b
            b = a
            a = t1 + t2
        }
        return intArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun expandSha256Schedule(words: MutableList<Int>, firstWord: Int = 16) {
        for (index in firstWord until 64) {
            val x = words[index - 2]
            val y = words[index - 15]
            val s1 = (x ushr 17) xor (x shl 15) xor (x ushr 19) xor (x shl 13) xor (x ushr 10)
            val s0 = (y ushr 7) xor (y shl 25) xor (y ushr 18) xor (y shl 14) xor (y ushr 3)
            words.add(s1 + words[index - 7] + s0 + words[index - 16])
        }
    }

    private fun sha256Init(data: ByteArray): IntArray {
        val words = MutableList(14) { 0 }
        words.add(
            ((data[0].toInt() and 0xFF) shl 16) or
                ((data[1].toInt() and 0xFF) shl 8) or
                (data[2].toInt() and 0xFF)
        )
        words.add(
            ((data[3].toInt() and 0xFF) shl 24) or
                ((data[4].toInt() and 0xFF) shl 16) or
                ((data[5].toInt() and 0xFF) shl 8) or
                (data[6].toInt() and 0xFF)
        )
        for (index in 16..29) {
            var value = SHA256_SCHEDULE[index - 16]
            if (index - 2 >= 14) {
                value += if (index == 16) sigma1(words[index - 2]) xor SHA256_SIGMA1_ADJUSTMENT
                else sigma1(words[index - 2])
            }
            if (index - 7 >= 14) value += words[index - 7]
            if (index - 15 >= 14) {
                value += if (index == 29) sigma0(words[index - 15]) xor SHA256_SIGMA0_ADJUSTMENT
                else sigma0(words[index - 15])
            }
            words.add(value)
        }
        words.add(
            sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] +
                SHA256_ADJUSTMENT - SHA256_ROUND_CONSTANTS[14]
        )
        expandSha256Schedule(words, 31)
        val working = sha256Rounds(SHA256_STATE, words, 14)
        return IntArray(8) { SHA256_INITIAL[it] + working[it] }
    }

    private fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "Token salt must contain at least seven bytes" }
        val length = 57 + data.size
        val padZeros = ((55 - length) % 64 + 64) % 64
        val paddedSize = (data.size - 7) + 1 + padZeros + 8
        val padded = ByteArray(paddedSize)
        data.copyInto(padded, 0, 7, data.size)
        padded[data.size - 7] = 0x80.toByte()
        val bitLen = (length * 8).toLong()
        for (i in 0 until 8) {
            padded[paddedSize - 8 + i] = ((bitLen ushr (56 - 8 * i)) and 0xFF).toByte()
        }
        var state = sha256Init(data.copyOfRange(0, 7))
        var offset = 0
        while (offset < padded.size) {
            val words = MutableList(16) { 0 }
            for (i in 0 until 16) {
                val o = offset + i * 4
                words[i] =
                    ((padded[o].toInt() and 0xFF) shl 24) or
                        ((padded[o + 1].toInt() and 0xFF) shl 16) or
                        ((padded[o + 2].toInt() and 0xFF) shl 8) or
                        (padded[o + 3].toInt() and 0xFF)
            }
            expandSha256Schedule(words)
            val working = sha256Rounds(state, words)
            state = IntArray(8) { state[it] + working[it] }
            offset += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (state[i] ushr 24).toByte()
            out[i * 4 + 1] = (state[i] ushr 16).toByte()
            out[i * 4 + 2] = (state[i] ushr 8).toByte()
            out[i * 4 + 3] = state[i].toByte()
        }
        return out
    }

    private fun le32(bytes: ByteArray, off: Int): Int =
        (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)

    private fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<Int, Int> {
        val keyA = le32(digest, 0) or 1
        val keyB = le32(digest, 4) or 1
        val factors = intArrayOf(keyA * CS64_FACTOR, keyB * CS64_FACTOR)
        val terms = mutableListOf<Int>()
        val offsets = mutableListOf<Int>()
        for ((index, pair) in CS64_COEFFICIENTS.withIndex()) {
            terms.add(pair.first * factors[index % 2])
            offsets.add(pair.second)
        }
        val wordsInput = byteArrayOf(0) + data
        for ((index, word) in wordsLe4Even(wordsInput).withIndex()) {
            var term = word * (if (index % 2 == 0) keyA else keyB)
            var offset = rol16(word) * (if (index % 2 == 0) u32(0xEF0569FB) else u32(0xC31713DB))
            if (index == 0) {
                term += CS64_ADJUSTMENT0 * factors[0]
                offset += CS64_ADJUSTMENT1
            }
            terms.add(term)
            offsets.add(offset)
        }
        var swapAcc = 0
        var swapLast = 0
        var state = 0
        var acc = 0
        var index = 0
        while (index < terms.size) {
            val x = terms[index]
            val y = terms[index + 1]
            var t = rol16(offsets[index] + x)
            var q = t * u32(0x76F50F34)
            swapAcc += rol16(q) * u32(0xC3EFEA97) + q
            t = rol16(offsets[index + 1] + y)
            q = t * u32(0x1881CE3C)
            swapLast = rol16(q) * u32(0x35BD1EC9) + q
            swapAcc += swapLast
            state = state * keyA + x
            state = rol16(state) * u32(0xCF98B111)
            state = rol16(state) * u32(0x87085B9F)
            state = rol16(state) * u32(0x12CEB96D)
            state = rol16(state) * u32(0x257E1D83)
            acc += state
            t = state * keyB + y
            t = rol16(t) * u32(0xA27416F5)
            t = rol16(t) * u32(0xD38396FF)
            state = rol16(rol16(t) * u32(0x7C932B89)) * u32(0xBFA49F69)
            acc += state
            index += 2
        }
        return Pair(swapLast xor state, swapAcc xor acc)
    }

    private fun ByteArray.toHexUpper(): String {
        val hex = "0123456789ABCDEF"
        val sb = StringBuilder(size * 2)
        for (b in this) {
            sb.append(hex[(b.toInt() ushr 4) and 0xF])
            sb.append(hex[b.toInt() and 0xF])
        }
        return sb.toString()
    }

    private fun tokenHash(data: ByteArray): Pair<String, String> {
        val digest = sha256Digest(data)
        val (cs0, cs1) = cs64Digest(data, digest)
        val csBytes = ByteArray(8)
        csBytes[0] = cs0.toByte()
        csBytes[1] = (cs0 ushr 8).toByte()
        csBytes[2] = (cs0 ushr 16).toByte()
        csBytes[3] = (cs0 ushr 24).toByte()
        csBytes[4] = cs1.toByte()
        csBytes[5] = (cs1 ushr 8).toByte()
        csBytes[6] = (cs1 ushr 16).toByte()
        csBytes[7] = (cs1 ushr 24).toByte()
        return Pair(csBytes.toHexUpper(), digest.toHexUpper())
    }

    /** Port of edge_tts.drm.generate_sec_ms_gec_v2 — Double arithmetic mirrors
     *  the Python float arithmetic exactly (same operations, same order). */
    fun generateSecMsGec(unixSeconds: Double): String {
        var ticks = unixSeconds
        ticks += WIN_EPOCH
        ticks -= ticks % 300.0
        ticks *= 1e7
        val strToHash = "${String.format(Locale.US, "%.0f", ticks)}$TRUSTED_CLIENT_TOKEN"
            .toByteArray(Charsets.US_ASCII)
        val (cs64, sha256) = tokenHash(strToHash)
        return "$cs64-$sha256"
    }

    fun generateSecMsGec(): String =
        generateSecMsGec(System.currentTimeMillis() / 1000.0)
}

