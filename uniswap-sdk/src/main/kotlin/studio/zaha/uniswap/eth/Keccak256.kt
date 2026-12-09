package studio.zaha.uniswap.eth

/**
 * Keccak-256 (Ethereum flavour, delimited suffix 0x01) implemented directly on
 * Keccak-f[1600]. JDK's SHA3-256 uses suffix 0x06 and produces different digests.
 */
object Keccak256 {
    private const val RATE = 136 // bytes (1088 bits) for Keccak-256

    private val ROUND_CONSTANTS: LongArray = ulongArrayOf(
0x0000000000000001uL, 0x0000000000008082uL, 0x800000000000808auL, 0x8000000080008000uL, 0x000000000000808buL, 0x0000000080000001uL, 0x8000000080008081uL, 0x8000000000008009uL, 0x000000000000008auL, 0x0000000000000088uL, 0x0000000080008009uL, 0x000000008000000auL, 0x000000008000808buL, 0x800000000000008buL, 0x8000000000008089uL, 0x8000000000008003uL, 0x8000000000008002uL, 0x8000000000000080uL, 0x000000000000800auL, 0x800000008000000auL, 0x8000000080008081uL, 0x8000000000008080uL, 0x0000000080000001uL, 0x8000000080008008uL
    ).let { arr -> LongArray(arr.size) { arr[it].toLong() } }

    // Rotation offsets indexed [x][y]
    private val ROTATION = arrayOf(
        intArrayOf(0, 36, 3, 41, 18),
        intArrayOf(1, 44, 10, 45, 2),
        intArrayOf(62, 6, 43, 15, 61),
        intArrayOf(28, 55, 25, 21, 56),
        intArrayOf(27, 20, 39, 8, 14),
    )

    fun hash(input: ByteArray): ByteArray {
        val state = LongArray(25)
        // Absorb with pad10*1 (Keccak suffix 0x01 ... final bit 0x80).
        var offset = 0
        while (input.size - offset >= RATE) {
            for (i in 0 until RATE) absorbByte(state, i, input[offset + i].toInt())
            permute(state)
            offset += RATE
        }
        val remaining = input.size - offset
        for (i in 0 until remaining) absorbByte(state, i, input[offset + i].toInt())
        absorbByte(state, remaining, 0x01)
        absorbByte(state, RATE - 1, 0x80)
        permute(state)
        val out = ByteArray(32)
        for (i in 0 until 32) {
            val lane = state[i / 8]
            out[i] = (lane ushr (8 * (i % 8))).toByte()
        }
        return out
    }

    fun hashHex(input: ByteArray): String = Hex.bytesToHex(hash(input))

    private fun absorbByte(state: LongArray, pos: Int, b: Int) {
        val lane = pos / 8
        val shift = 8 * (pos % 8)
        state[lane] = state[lane] xor ((b.toLong() and 0xFFL) shl shift)
    }

    private fun permute(state: LongArray) {
        val c = LongArray(5)
        val d = LongArray(5)
        val bArr = LongArray(25)
        for (round in 0 until 24) {
            // theta
            for (x in 0 until 5) {
                c[x] = state[x] xor state[x + 5] xor state[x + 10] xor state[x + 15] xor state[x + 20]
            }
            for (x in 0 until 5) {
                d[x] = c[(x + 4) % 5] xor rotateLeft(c[(x + 1) % 5], 1)
            }
            for (y in 0 until 5) {
                for (x in 0 until 5) {
                    state[x + 5 * y] = state[x + 5 * y] xor d[x]
                }
            }
            // rho + pi
            for (x in 0 until 5) {
                for (y in 0 until 5) {
                    val src = x + 5 * y
                    val destX = y
                    val destY = (2 * x + 3 * y) % 5
                    bArr[destX + 5 * destY] = rotateLeft(state[src], ROTATION[x][y])
                }
            }
            // chi
            for (y in 0 until 5) {
                for (x in 0 until 5) {
                    state[x + 5 * y] = bArr[x + 5 * y] xor
                        (bArr[(x + 1) % 5 + 5 * y].inv() and bArr[(x + 2) % 5 + 5 * y])
                }
            }
            // iota
            state[0] = state[0] xor ROUND_CONSTANTS[round]
        }
    }

    private fun rotateLeft(value: Long, shift: Int): Long =
        if (shift == 0) value else (value shl shift) or (value ushr (64 - shift))
}
