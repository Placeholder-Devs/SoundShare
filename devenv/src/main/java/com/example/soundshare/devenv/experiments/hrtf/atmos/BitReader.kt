package com.example.soundshare.devenv.experiments.hrtf.atmos

/**
 * Bounds-checked, MSB-first bitstream reader over a byte array slice.
 *
 * Never mutates [data] and never throws on truncated or malformed streams;
 * instead sets [hasOverflowed] and returns sentinel values (`-1`, `false`, or `null`).
 */
class BitReader private constructor(
    private val data: ByteArray,
    private val startBit: Int,
    private val endBit: Int,
    initialOverflow: Boolean,
) {
    constructor(
        data: ByteArray,
        offset: Int = 0,
        byteLength: Int = data.size - offset,
    ) : this(
        data = data,
        startBit = computeStartBit(data, offset, byteLength),
        endBit = computeEndBit(data, offset, byteLength),
        initialOverflow = !isValidRange(data, offset, byteLength),
    )

    private var cursorBit: Int = startBit

    var hasOverflowed: Boolean = initialOverflow
        private set

    val bitPosition: Int
        get() = cursorBit - startBit

    val bitsRemaining: Int
        get() = (endBit - cursorBit).coerceAtLeast(0)

    val isByteAligned: Boolean
        get() = (bitPosition and 7) == 0

    /**
     * Reads [n] bits (`0..31`) MSB-first as an unsigned integer, or returns `-1`
     * and sets [hasOverflowed] if [n] is out of range or exceeds [bitsRemaining].
     * For 32-bit reads use [readBitsLong].
     */
    fun readBits(n: Int): Int {
        if (hasOverflowed || n < 0 || n > 31 || n > bitsRemaining) {
            hasOverflowed = true
            return -1
        }
        if (n == 0) return 0
        val value = readBitsUnchecked(n)
        return value.toInt()
    }

    /**
     * Reads [n] bits (`0..62`) MSB-first as a non-negative [Long], or returns `-1L`
     * and sets [hasOverflowed] on invalid width or bounds exhaustion.
     */
    fun readBitsLong(n: Int): Long {
        if (hasOverflowed || n < 0 || n > 62 || n > bitsRemaining) {
            hasOverflowed = true
            return -1L
        }
        if (n == 0) return 0L
        return readBitsUnchecked(n)
    }

    /**
     * Reads 1 bit as a [Boolean], or returns `false` and sets [hasOverflowed]
     * when no bits remain.
     */
    fun readFlag(): Boolean {
        if (hasOverflowed || bitsRemaining < 1) {
            hasOverflowed = true
            return false
        }
        val bit = (data[cursorBit ushr 3].toInt() ushr (7 - (cursorBit and 7))) and 1
        cursorBit++
        return bit != 0
    }

    /**
     * Reads a two's-complement signed [n]-bit integer (`1..31`).
     * Returns `0` and sets [hasOverflowed] on bounds exhaustion or invalid width.
     */
    fun readSignedBits(n: Int): Int {
        if (n < 1 || n > 31) {
            hasOverflowed = true
            return 0
        }
        val raw = readBits(n)
        if (raw < 0) return 0
        val signBit = 1 shl (n - 1)
        return if ((raw and signBit) != 0) raw - (1 shl n) else raw
    }

    /**
     * Skips [n] bits without allocating. Returns `false` and sets [hasOverflowed]
     * if [n] is negative or exceeds [bitsRemaining].
     */
    fun skipBits(n: Int): Boolean {
        if (hasOverflowed || n < 0 || n > bitsRemaining) {
            hasOverflowed = true
            return false
        }
        cursorBit += n
        return true
    }

    /**
     * Reads an ETSI TS 102 366 / TS 103 420 `variable_bits(n)` integer with
     * `n`-bit groups followed by 1 continuation bit per group.
     *
     * When [allowContinuationAtLimit] is `false` (EMDF H.2.1.2.1), a `1` continuation
     * bit on the final allowed group is treated as overflow (`-1`).
     * When `true` (OAMD 5.5.1 `variable_bits_max`), reading stops cleanly at [maxGroups].
     */
    fun readVariableBits(
        n: Int,
        maxGroups: Int = 31,
        allowContinuationAtLimit: Boolean = false,
    ): Int {
        if (hasOverflowed || n <= 0 || n > 30 || maxGroups <= 0) {
            hasOverflowed = true
            return -1
        }
        var value = 0L
        val step = 1L shl n
        for (group in 1..maxGroups) {
            val chunk = readBitsLong(n)
            if (chunk < 0L) return -1
            value += chunk
            if (value > Int.MAX_VALUE) {
                hasOverflowed = true
                return -1
            }
            val readMore = readFlag()
            if (hasOverflowed) return -1
            if (!readMore) {
                return value.toInt()
            }
            if (group == maxGroups) {
                if (allowContinuationAtLimit) {
                    return value.toInt()
                }
                hasOverflowed = true
                return -1
            }
            if (value > (Int.MAX_VALUE - step) / step) {
                hasOverflowed = true
                return -1
            }
            value = (value shl n) + step
        }
        hasOverflowed = true
        return -1
    }

    /**
     * Advances to the next byte boundary relative to the reader start.
     * Returns `false` and sets [hasOverflowed] if insufficient bits remain.
     */
    fun alignToByte(): Boolean {
        if (hasOverflowed) return false
        val misalignment = bitPosition and 7
        if (misalignment == 0) return true
        return skipBits(8 - misalignment)
    }

    /**
     * Reads [count] octets MSB-first into a new [ByteArray], or returns `null`
     * and sets [hasOverflowed] if [count] is negative or exceeds available bytes.
     */
    fun readBytes(count: Int): ByteArray? {
        if (hasOverflowed || count < 0 || count.toLong() * 8L > bitsRemaining.toLong()) {
            hasOverflowed = true
            return null
        }
        val out = ByteArray(count)
        for (i in 0 until count) {
            val b = readBits(8)
            if (b < 0) return null
            out[i] = b.toByte()
        }
        return out
    }

    /**
     * Advances this reader by [bitCount] bits and returns a child [BitReader]
     * restricted strictly to that window without copying bytes.
     */
    fun sliceBits(bitCount: Int): BitReader? {
        if (hasOverflowed || bitCount < 0 || bitCount > bitsRemaining) {
            hasOverflowed = true
            return null
        }
        val start = cursorBit
        val end = start + bitCount
        cursorBit = end
        return BitReader(
            data = data,
            startBit = start,
            endBit = end,
            initialOverflow = false,
        )
    }

    private fun readBitsUnchecked(n: Int): Long {
        var acc = 0L
        var remaining = n
        while (remaining > 0) {
            val byteIndex = cursorBit ushr 3
            val bitOffset = cursorBit and 7
            val availInByte = 8 - bitOffset
            val take = if (remaining < availInByte) remaining else availInByte
            val shift = availInByte - take
            val mask = (1 shl take) - 1
            val bits = (data[byteIndex].toInt() ushr shift) and mask
            acc = (acc shl take) or bits.toLong()
            cursorBit += take
            remaining -= take
        }
        return acc
    }

    companion object {
        private fun isValidRange(data: ByteArray, offset: Int, byteLength: Int): Boolean {
            if (offset < 0 || byteLength < 0) return false
            val end = offset.toLong() + byteLength.toLong()
            if (end > data.size.toLong()) return false
            return end * 8L <= Int.MAX_VALUE.toLong()
        }

        private fun computeStartBit(data: ByteArray, offset: Int, byteLength: Int): Int =
            if (isValidRange(data, offset, byteLength)) offset * 8 else 0

        private fun computeEndBit(data: ByteArray, offset: Int, byteLength: Int): Int =
            if (isValidRange(data, offset, byteLength)) (offset + byteLength) * 8 else 0
    }
}
