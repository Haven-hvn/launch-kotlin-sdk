package studio.zaha.uniswap.helpers

import studio.zaha.uniswap.core.Percent
import java.math.BigInteger

/** Port of the monorepo's the monorepo helper modules. */

const val BIPS_BASE: Int = 10_000

fun assertBasisPoints(value: Int, label: String) {
    require(value in 0..BIPS_BASE) {
        "Invalid $label: $value. Must be an integer between 0 and 10000 basis points (0-100%)."
    }
}

fun percentFromBips(bps: Int): Percent {
    assertBasisPoints(bps, "bps")
    return Percent(bps, BIPS_BASE)
}

fun calculateMinimumOutput(expectedOutput: BigInteger, slippageBps: Int): BigInteger {
    assertBasisPoints(slippageBps, "slippageBps")
    val numerator = BigInteger.valueOf((BIPS_BASE - slippageBps).toLong())
    val denominator = BigInteger.valueOf(BIPS_BASE.toLong())
    return expectedOutput.multiply(numerator).divide(denominator)
}

fun calculateMaximumInput(expectedInput: BigInteger, slippageBps: Int): BigInteger {
    assertBasisPoints(slippageBps, "slippageBps")
    val numerator = BigInteger.valueOf((BIPS_BASE + slippageBps).toLong())
    val denominator = BigInteger.valueOf(BIPS_BASE.toLong())
    return expectedInput.multiply(numerator).divide(denominator)
}

/** Sorts two token addresses lexicographically (case-insensitive). */
fun sortTokens(currency0: String, currency1: String): Pair<String, String> =
    if (currency0.lowercase() < currency1.lowercase()) currency0 to currency1 else currency1 to currency0

/** Decodes a signed 24-bit integer from packed position info at a bit offset. */
fun decodeInt24FromInfo(info: BigInteger, shift: Int): Int {
    val raw = info.shiftRight(shift).and(BigInteger("ffffff", 16))
    return if (raw >= BigInteger("800000", 16)) {
        raw.subtract(BigInteger("1000000", 16)).toInt()
    } else {
        raw.toInt()
    }
}

data class DecodedPositionInfo(
    val hasSubscriber: Int,
    val tickLower: Int,
    val tickUpper: Int,
    val poolId: BigInteger,
)

/** Decodes packed `uint256` PositionInfo from `getPoolAndPositionInfo`. */
fun decodePositionInfo(info: BigInteger): DecodedPositionInfo = DecodedPositionInfo(
    hasSubscriber = info.and(BigInteger("ff", 16)).toInt(),
    tickLower = decodeInt24FromInfo(info, 8),
    tickUpper = decodeInt24FromInfo(info, 32),
    poolId = info.shiftRight(56),
)
