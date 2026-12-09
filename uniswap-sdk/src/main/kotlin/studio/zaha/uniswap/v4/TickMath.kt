package studio.zaha.uniswap.v4

import studio.zaha.uniswap.core.MaxUint256
import java.math.BigInteger
import kotlin.math.abs
import kotlin.math.round

/** Port of `@uniswap/v3-sdk` TickMath + nearestUsableTick + encodeSqrtRatioX96. */
object TickMath {
    const val MIN_TICK: Int = -887272
    const val MAX_TICK: Int = -MIN_TICK
    val MIN_SQRT_RATIO: BigInteger = BigInteger("4295128739")
    val MAX_SQRT_RATIO: BigInteger = BigInteger("1461446703485210103287273052203988822378723970342")

    private val Q32: BigInteger = BigInteger.ONE.shiftLeft(32)
    private val ZERO: BigInteger = BigInteger.ZERO
    private val ONE: BigInteger = BigInteger.ONE

    private fun mulShift(value: BigInteger, mulBy: String): BigInteger =
        value.multiply(BigInteger(mulBy, 16)).shiftRight(128)

    fun getSqrtRatioAtTick(tick: Int): BigInteger {
        require(tick >= MIN_TICK && tick <= MAX_TICK) { "TICK" }
        val absTick = abs(tick)
        var ratio = if (absTick and 0x1 != 0) {
            BigInteger("fffcb933bd6fad37aa2d162d1a594001", 16)
        } else {
            BigInteger("100000000000000000000000000000000", 16)
        }
        if (absTick and 0x2 != 0) ratio = mulShift(ratio, "fff97272373d413259a46990580e213a")
        if (absTick and 0x4 != 0) ratio = mulShift(ratio, "fff2e50f5f656932ef12357cf3c7fdcc")
        if (absTick and 0x8 != 0) ratio = mulShift(ratio, "ffe5caca7e10e4e61c3624eaa0941cd0")
        if (absTick and 0x10 != 0) ratio = mulShift(ratio, "ffcb9843d60f6159c9db58835c926644")
        if (absTick and 0x20 != 0) ratio = mulShift(ratio, "ff973b41fa98c081472e6896dfb254c0")
        if (absTick and 0x40 != 0) ratio = mulShift(ratio, "ff2ea16466c96a3843ec78b326b52861")
        if (absTick and 0x80 != 0) ratio = mulShift(ratio, "fe5dee046a99a2a811c461f1969c3053")
        if (absTick and 0x100 != 0) ratio = mulShift(ratio, "fcbe86c7900a88aedcffc83b479aa3a4")
        if (absTick and 0x200 != 0) ratio = mulShift(ratio, "f987a7253ac413176f2b074cf7815e54")
        if (absTick and 0x400 != 0) ratio = mulShift(ratio, "f3392b0822b70005940c7a398e4b70f3")
        if (absTick and 0x800 != 0) ratio = mulShift(ratio, "e7159475a2c29b7443b29c7fa6e889d9")
        if (absTick and 0x1000 != 0) ratio = mulShift(ratio, "d097f3bdfd2022b8845ad8f792aa5825")
        if (absTick and 0x2000 != 0) ratio = mulShift(ratio, "a9f746462d870fdf8a65dc1f90e061e5")
        if (absTick and 0x4000 != 0) ratio = mulShift(ratio, "70d869a156d2a1b890bb3df62baf32f7")
        if (absTick and 0x8000 != 0) ratio = mulShift(ratio, "31be135f97d08fd981231505542fcfa6")
        if (absTick and 0x10000 != 0) ratio = mulShift(ratio, "9aa508b5b7a84e1c677de54f3e99bc9")
        if (absTick and 0x20000 != 0) ratio = mulShift(ratio, "5d6af8dedb81196699c329225ee604")
        if (absTick and 0x40000 != 0) ratio = mulShift(ratio, "2216e584f5fa1ea926041bedfe98")
        if (absTick and 0x80000 != 0) ratio = mulShift(ratio, "48a170391f7dc42444e8fa2")
        if (tick > 0) ratio = MaxUint256.divide(ratio)
        return if (ratio.remainder(Q32) > ZERO) ratio.divide(Q32) + ONE else ratio.divide(Q32)
    }

    fun getTickAtSqrtRatio(sqrtRatioX96: BigInteger): Int {
        require(sqrtRatioX96 >= MIN_SQRT_RATIO && sqrtRatioX96 < MAX_SQRT_RATIO) { "SQRT_RATIO" }
        val sqrtRatioX128 = sqrtRatioX96.shiftLeft(32)
        val msb = mostSignificantBit(sqrtRatioX128)
        var r: BigInteger
        if (msb >= 128) {
            r = sqrtRatioX128.shiftRight(msb - 127)
        } else {
            r = sqrtRatioX128.shiftLeft(127 - msb)
        }
        var log2 = BigInteger.valueOf((msb - 128).toLong()).shiftLeft(64)
        for (i in 0 until 14) {
            r = r.multiply(r).shiftRight(127)
            val f = r.shiftRight(128)
            log2 = log2.or(f.shiftLeft(63 - i))
            r = r.shiftRight(f.toInt())
        }
        val logSqrt10001 = log2.multiply(BigInteger("255738958999603826347141"))
        val tickLow = logSqrt10001
            .subtract(BigInteger("3402992956809132418596140100660247210"))
            .shiftRight(128).toInt()
        val tickHigh = logSqrt10001
            .add(BigInteger("291339464771989622907027621153398088495"))
            .shiftRight(128).toInt()
        return if (tickLow == tickHigh) {
            tickLow
        } else if (getSqrtRatioAtTick(tickHigh) <= sqrtRatioX96) {
            tickHigh
        } else {
            tickLow
        }
    }

    fun mostSignificantBit(x: BigInteger): Int {
        require(x > ZERO) { "ZERO" }
        require(x <= MaxUint256) { "MAX" }
        return x.bitLength() - 1
    }
}

fun nearestUsableTick(tick: Int, tickSpacing: Int): Int {
    require(tickSpacing > 0) { "TICK_SPACING" }
    require(tick in TickMath.MIN_TICK..TickMath.MAX_TICK) { "TICK_BOUND" }
    val rounded = (round(tick.toDouble() / tickSpacing) * tickSpacing).toInt()
    return when {
        rounded < TickMath.MIN_TICK -> rounded + tickSpacing
        rounded > TickMath.MAX_TICK -> rounded - tickSpacing
        else -> rounded
    }
}

/** `@uniswap/v3-sdk` encodeSqrtRatioX96(amount1, amount0). */
fun encodeSqrtRatioX96(amount1: BigInteger, amount0: BigInteger): BigInteger {
    val numerator = amount1.shiftLeft(192)
    val ratioX192 = numerator.divide(amount0)
    return studio.zaha.uniswap.core.sqrtFloor(ratioX192)
}
