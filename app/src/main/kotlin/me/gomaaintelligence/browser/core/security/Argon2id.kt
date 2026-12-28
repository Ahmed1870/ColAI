package me.gomaaintelligence.browser.core.security

/**
 * Argon2id (RFC 9106, version 0x13) in pure Kotlin.
 *
 * Why not a native library: the vault must hash PINs identically on the
 * phone and in JVM unit tests, with no per-ABI .so and no extra dependency
 * surface. This implementation is verified against the reference libargon2
 * with fixed vectors in Argon2idTest (regenerate with
 * scripts/argon2-vectors.py). It is a KDF, not a cipher; the construction
 * follows RFC 9106 section 3 exactly (Blake2b + compression G + BlaMka).
 *
 * Callers own wiping the password byte array they pass in.
 */
object Argon2id {

    /**
     * OWASP minimum profile (19 MiB, t=2, p=1). Pure-Kotlin speed on a real
     * phone must be measured before raising it; params travel inside each
     * record, so raising later only affects new records.
     */
    data class Params(
        val memoryKiB: Int = 19 * 1024,
        val iterations: Int = 2,
        val parallelism: Int = 1,
        val hashLength: Int = 32,
        val saltLength: Int = 16
    ) {
        init {
            require(memoryKiB >= 8 * parallelism) { "memory too small" }
            require(iterations >= 1) { "iterations must be >= 1" }
            require(parallelism >= 1) { "parallelism must be >= 1" }
            require(hashLength >= 16) { "hash too short" }
            require(saltLength >= 8) { "salt too short" }
        }
    }

    val DEFAULT_PARAMS = Params()

    /**
     * Derive [Params.hashLength] bytes from [password] and [salt].
     * [secret] and [associatedData] exist only so the RFC 9106 test vector
     * can be reproduced in tests; production callers leave them empty.
     */
    fun hash(
        password: ByteArray,
        salt: ByteArray,
        params: Params = DEFAULT_PARAMS,
        secret: ByteArray = ByteArray(0),
        associatedData: ByteArray = ByteArray(0)
    ): ByteArray {
        val lanes = params.parallelism
        val segmentLength = params.memoryKiB / (lanes * 4)
        require(segmentLength >= 2) { "memory too small for parallelism" }
        val laneLength = segmentLength * 4
        val memoryBlocks = laneLength * lanes

        // H0 = Blake2b-512 over the parameter block (RFC 9106 3.2.1).
        val h0Input = ByteArrayOutput().apply {
            le32(lanes); le32(params.hashLength); le32(params.memoryKiB)
            le32(params.iterations); le32(0x13); le32(2) // version, Argon2id
            le32(password.size); bytes(password)
            le32(salt.size); bytes(salt)
            le32(secret.size); bytes(secret)
            le32(associatedData.size); bytes(associatedData)
        }.toByteArray()
        val h0 = Blake2b.hash(64, h0Input)

        val memory = Array(memoryBlocks) { LongArray(128) }
        // First two blocks of every lane: H'(1024, H0 || LE32(i) || LE32(lane)).
        for (lane in 0 until lanes) {
            for (i in 0..1) {
                val seed = ByteArrayOutput().apply {
                    bytes(h0); le32(i); le32(lane)
                }.toByteArray()
                val blockBytes = blake2bLong(1024, seed)
                bytesToBlock(blockBytes, memory[lane * laneLength + i])
            }
        }

        val zeroBlock = LongArray(128)
        val inputBlock = LongArray(128)
        val addressBlock = LongArray(128)
        val tmpBlock = LongArray(128)

        for (pass in 0 until params.iterations) {
            for (slice in 0 until 4) {
                for (lane in 0 until lanes) {
                    fillSegment(
                        memory, pass, slice, lane, lanes, segmentLength, laneLength,
                        params, zeroBlock, inputBlock, addressBlock, tmpBlock
                    )
                }
            }
        }

        // Final: XOR the last block of each lane, then H'.
        val finalBlock = memory[laneLength - 1].copyOf()
        for (lane in 1 until lanes) {
            val last = memory[lane * laneLength + laneLength - 1]
            for (i in 0 until 128) finalBlock[i] = finalBlock[i] xor last[i]
        }
        val result = blake2bLong(params.hashLength, blockToBytes(finalBlock))
        // Best-effort wipe of the working memory.
        for (block in memory) block.fill(0)
        finalBlock.fill(0)
        return result
    }

    private fun fillSegment(
        memory: Array<LongArray>,
        pass: Int,
        slice: Int,
        lane: Int,
        lanes: Int,
        segmentLength: Int,
        laneLength: Int,
        params: Params,
        zeroBlock: LongArray,
        inputBlock: LongArray,
        addressBlock: LongArray,
        tmpBlock: LongArray
    ) {
        // Argon2id: data-independent addressing for the first half of pass 0.
        val dataIndependent = pass == 0 && slice < 2
        if (dataIndependent) {
            inputBlock.fill(0)
            inputBlock[0] = pass.toLong()
            inputBlock[1] = lane.toLong()
            inputBlock[2] = slice.toLong()
            inputBlock[3] = (laneLength * lanes).toLong()
            inputBlock[4] = params.iterations.toLong()
            inputBlock[5] = 2L // Argon2id
        }
        var startingIndex = 0
        if (pass == 0 && slice == 0) {
            startingIndex = 2
            if (dataIndependent) nextAddressBlock(zeroBlock, inputBlock, addressBlock, tmpBlock)
        }

        val laneBase = lane * laneLength
        var currOffset = laneBase + slice * segmentLength + startingIndex
        var prevOffset = if (currOffset % laneLength == 0) {
            currOffset + laneLength - 1
        } else {
            currOffset - 1
        }

        for (i in startingIndex until segmentLength) {
            val pseudoRand: Long = if (dataIndependent) {
                if (i % 128 == 0) nextAddressBlock(zeroBlock, inputBlock, addressBlock, tmpBlock)
                addressBlock[i % 128]
            } else {
                memory[prevOffset][0]
            }
            val refLane = if (pass == 0 && slice == 0) {
                lane
            } else {
                ((pseudoRand ushr 32) % lanes).toInt()
            }
            val refIndex = indexAlpha(
                pass, slice, i, pseudoRand and 0xFFFF_FFFFL,
                sameLane = refLane == lane,
                segmentLength = segmentLength, laneLength = laneLength
            )
            val refOffset = refLane * laneLength + refIndex
            compressG(memory[prevOffset], memory[refOffset], memory[currOffset], withXor = pass != 0)

            prevOffset = currOffset
            currOffset++
        }
    }

    private fun nextAddressBlock(
        zeroBlock: LongArray,
        inputBlock: LongArray,
        addressBlock: LongArray,
        tmpBlock: LongArray
    ) {
        inputBlock[6]++
        compressG(zeroBlock, inputBlock, tmpBlock, withXor = false)
        compressG(zeroBlock, tmpBlock, addressBlock, withXor = false)
    }

    /** Reference index selection, RFC 9106 3.2.1. */
    private fun indexAlpha(
        pass: Int,
        slice: Int,
        index: Int,
        pseudoRandLow: Long,
        sameLane: Boolean,
        segmentLength: Int,
        laneLength: Int
    ): Int {
        val referenceAreaSize: Long = if (pass == 0) {
            if (slice == 0) {
                (index - 1).toLong()
            } else if (sameLane) {
                (slice * segmentLength + index - 1).toLong()
            } else {
                (slice * segmentLength + if (index == 0) -1 else 0).toLong()
            }
        } else {
            if (sameLane) {
                (laneLength - segmentLength + index - 1).toLong()
            } else {
                (laneLength - segmentLength + if (index == 0) -1 else 0).toLong()
            }
        }
        var relative = pseudoRandLow
        relative = (relative * relative) ushr 32
        relative = referenceAreaSize - 1 - ((referenceAreaSize * relative) ushr 32)
        val startPosition = if (pass != 0) {
            if (slice == 3) 0 else (slice + 1) * segmentLength
        } else {
            0
        }
        return ((startPosition + relative) % laneLength).toInt()
    }

    /** Compression G with BlaMka round P (RFC 9106 3.2.2). */
    private fun compressG(x: LongArray, y: LongArray, out: LongArray, withXor: Boolean) {
        val r = LongArray(128)
        val z = LongArray(128)
        for (i in 0 until 128) {
            r[i] = x[i] xor y[i]
            z[i] = r[i]
        }
        // Rows, then columns of the 8x8 matrix of 16-byte registers.
        for (row in 0 until 8) {
            blamkaRound(z, IntArray(16) { row * 16 + it })
        }
        for (col in 0 until 8) {
            blamkaRound(z, IntArray(16) { (it / 2) * 16 + col * 2 + (it % 2) })
        }
        for (i in 0 until 128) {
            val value = z[i] xor r[i]
            out[i] = if (withXor) out[i] xor value else value
        }
    }

    private fun blamkaRound(v: LongArray, idx: IntArray) {
        fun g(a: Int, b: Int, c: Int, d: Int) {
            val ia = idx[a]; val ib = idx[b]; val ic = idx[c]; val id = idx[d]
            v[ia] = v[ia] + v[ib] + 2L * (v[ia] and 0xFFFF_FFFFL) * (v[ib] and 0xFFFF_FFFFL)
            v[id] = java.lang.Long.rotateRight(v[id] xor v[ia], 32)
            v[ic] = v[ic] + v[id] + 2L * (v[ic] and 0xFFFF_FFFFL) * (v[id] and 0xFFFF_FFFFL)
            v[ib] = java.lang.Long.rotateRight(v[ib] xor v[ic], 24)
            v[ia] = v[ia] + v[ib] + 2L * (v[ia] and 0xFFFF_FFFFL) * (v[ib] and 0xFFFF_FFFFL)
            v[id] = java.lang.Long.rotateRight(v[id] xor v[ia], 16)
            v[ic] = v[ic] + v[id] + 2L * (v[ic] and 0xFFFF_FFFFL) * (v[id] and 0xFFFF_FFFFL)
            v[ib] = java.lang.Long.rotateRight(v[ib] xor v[ic], 63)
        }
        g(0, 4, 8, 12); g(1, 5, 9, 13); g(2, 6, 10, 14); g(3, 7, 11, 15)
        g(0, 5, 10, 15); g(1, 6, 11, 12); g(2, 7, 8, 13); g(3, 4, 9, 14)
    }

    /** Variable-length hash H' (RFC 9106 3.2.3). */
    internal fun blake2bLong(outLength: Int, input: ByteArray): ByteArray {
        val leOut = byteArrayOf(
            (outLength and 0xFF).toByte(),
            ((outLength ushr 8) and 0xFF).toByte(),
            ((outLength ushr 16) and 0xFF).toByte(),
            ((outLength ushr 24) and 0xFF).toByte()
        )
        if (outLength <= 64) {
            return Blake2b.hash(outLength, leOut + input)
        }
        val out = ByteArray(outLength)
        var v = Blake2b.hash(64, leOut + input)
        System.arraycopy(v, 0, out, 0, 32)
        var pos = 32
        while (outLength - pos > 64) {
            v = Blake2b.hash(64, v)
            System.arraycopy(v, 0, out, pos, 32)
            pos += 32
        }
        val last = Blake2b.hash(outLength - pos, v)
        System.arraycopy(last, 0, out, pos, last.size)
        return out
    }

    private fun bytesToBlock(bytes: ByteArray, block: LongArray) {
        for (i in 0 until 128) {
            var value = 0L
            for (j in 0 until 8) {
                value = value or ((bytes[i * 8 + j].toLong() and 0xFF) shl (8 * j))
            }
            block[i] = value
        }
    }

    private fun blockToBytes(block: LongArray): ByteArray {
        val bytes = ByteArray(1024)
        for (i in 0 until 128) {
            for (j in 0 until 8) {
                bytes[i * 8 + j] = (block[i] ushr (8 * j)).toByte()
            }
        }
        return bytes
    }

    private class ByteArrayOutput {
        private var buffer = ByteArray(256)
        private var size = 0

        fun le32(value: Int) {
            ensure(4)
            buffer[size++] = (value and 0xFF).toByte()
            buffer[size++] = ((value ushr 8) and 0xFF).toByte()
            buffer[size++] = ((value ushr 16) and 0xFF).toByte()
            buffer[size++] = ((value ushr 24) and 0xFF).toByte()
        }

        fun bytes(data: ByteArray) {
            ensure(data.size)
            System.arraycopy(data, 0, buffer, size, data.size)
            size += data.size
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)

        private fun ensure(extra: Int) {
            if (size + extra > buffer.size) {
                buffer = buffer.copyOf(maxOf(buffer.size * 2, size + extra))
            }
        }
    }
}

/** Blake2b (RFC 7693), unkeyed, digest length 1..64. Pure Kotlin. */
internal object Blake2b {

    private val IV = longArrayOf(
        0x6a09e667f3bcc908uL.toLong(), 0xbb67ae8584caa73buL.toLong(),
        0x3c6ef372fe94f82buL.toLong(), 0xa54ff53a5f1d36f1uL.toLong(),
        0x510e527fade682d1uL.toLong(), 0x9b05688c2b3e6c1fuL.toLong(),
        0x1f83d9abfb41bd6buL.toLong(), 0x5be0cd19137e2179uL.toLong()
    )

    private val SIGMA = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
        intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
        intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
        intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
        intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
        intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
        intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
        intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
        intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
        intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
        intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3)
    )

    fun hash(digestLength: Int, input: ByteArray): ByteArray {
        require(digestLength in 1..64) { "digest length out of range" }
        val h = IV.copyOf()
        // Parameter block: digest length, key length 0, fanout 1, depth 1.
        h[0] = h[0] xor 0x01010000L xor digestLength.toLong()

        var offset = 0
        var counter = 0L
        // All but the last block.
        while (input.size - offset > 128) {
            counter += 128
            compress(h, input, offset, counter, last = false)
            offset += 128
        }
        val lastBlock = ByteArray(128)
        val remaining = input.size - offset
        System.arraycopy(input, offset, lastBlock, 0, remaining)
        counter += remaining
        compress(h, lastBlock, 0, counter, last = true)

        val out = ByteArray(digestLength)
        for (i in 0 until digestLength) {
            out[i] = (h[i / 8] ushr (8 * (i % 8))).toByte()
        }
        return out
    }

    private fun compress(h: LongArray, block: ByteArray, offset: Int, counter: Long, last: Boolean) {
        val m = LongArray(16)
        for (i in 0 until 16) {
            var value = 0L
            for (j in 0 until 8) {
                value = value or ((block[offset + i * 8 + j].toLong() and 0xFF) shl (8 * j))
            }
            m[i] = value
        }
        val v = LongArray(16)
        System.arraycopy(h, 0, v, 0, 8)
        System.arraycopy(IV, 0, v, 8, 8)
        v[12] = v[12] xor counter
        // v[13] ^= counter high bits (zero for our input sizes)
        if (last) v[14] = v[14].inv()

        fun g(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
            v[a] = v[a] + v[b] + x
            v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
            v[c] = v[c] + v[d]
            v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
            v[a] = v[a] + v[b] + y
            v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
            v[c] = v[c] + v[d]
            v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
        }

        for (round in 0 until 12) {
            val s = SIGMA[round]
            g(0, 4, 8, 12, m[s[0]], m[s[1]])
            g(1, 5, 9, 13, m[s[2]], m[s[3]])
            g(2, 6, 10, 14, m[s[4]], m[s[5]])
            g(3, 7, 11, 15, m[s[6]], m[s[7]])
            g(0, 5, 10, 15, m[s[8]], m[s[9]])
            g(1, 6, 11, 12, m[s[10]], m[s[11]])
            g(2, 7, 8, 13, m[s[12]], m[s[13]])
            g(3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for (i in 0 until 8) h[i] = h[i] xor v[i] xor v[i + 8]
    }
}
