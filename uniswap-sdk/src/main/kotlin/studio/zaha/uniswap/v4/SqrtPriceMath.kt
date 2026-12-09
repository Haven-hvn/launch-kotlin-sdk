package studio.zaha.uniswap.v4

import java.math.BigInteger

/** Port of `@uniswap/v3-sdk` SqrtPriceMath (amount deltas) + FullMath + liquidity amounts. */
object FullMath {
    fun mulDivRoundingUp(a: BigInteger, b: BigInteger, denominator: BigInteger): BigInteger {
        val product = a.multiply(b)
        var result = product.divide(denominator)
        if (product.remainder(denominator) != BigInteger.ZERO) {
            result = result.add(BigInteger.ONE)
        }
        return result
    }
}

object SqrtPriceMath {
    private val Q96: BigInteger = BigInteger.ONE.shiftLeft(96)
    private val ONE: BigInteger = BigInteger.ONE

    fun getAmount0Delta(
        sqrtRatioAX96: BigInteger,
        sqrtRatioBX96: BigInteger,
        liquidity: BigInteger,
        roundUp: Boolean,
    ): BigInteger {
        var a = sqrtRatioAX96
        var b = sqrtRatioBX96
        if (a > b) {
            val tmp = a; a = b; b = tmp
        }
        val numerator1 = liquidity.shiftLeft(96)
        val numerator2 = b.subtract(a)
        return if (roundUp) {
            FullMath.mulDivRoundingUp(
                FullMath.mulDivRoundingUp(numerator1, numerator2, b), ONE, a,
            )
        } else {
            numerator1.multiply(numerator2).divide(b).divide(a)
        }
    }

    fun getAmount1Delta(
        sqrtRatioAX96: BigInteger,
        sqrtRatioBX96: BigInteger,
        liquidity: BigInteger,
        roundUp: Boolean,
    ): BigInteger {
        var a = sqrtRatioAX96
        var b = sqrtRatioBX96
        if (a > b) {
            val tmp = a; a = b; b = tmp
        }
        return if (roundUp) {
            FullMath.mulDivRoundingUp(liquidity, b.subtract(a), Q96)
        } else {
            liquidity.multiply(b.subtract(a)).divide(Q96)
        }
    }
}

object LiquidityAmounts {
    private val Q96: BigInteger = BigInteger.ONE.shiftLeft(96)

    private fun maxLiquidityForAmount0Imprecise(
        sqrtRatioAX96: BigInteger,
        sqrtRatioBX96: BigInteger,
        amount0: BigInteger,
    ): BigInteger {
        var a = sqrtRatioAX96
        var b = sqrtRatioBX96
        if (a > b) {
            val tmp = a; a = b; b = tmp
        }
        val intermediate = a.multiply(b).divide(Q96)
        return amount0.multiply(intermediate).divide(b.subtract(a))
    }

    private fun maxLiquidityForAmount0Precise(
        sqrtRatioAX96: BigInteger,
        sqrtRatioBX96: BigInteger,
        amount0: BigInteger,
    ): BigInteger {
        var a = sqrtRatioAX96
        var b = sqrtRatioBX96
        if (a > b) {
            val tmp = a; a = b; b = tmp
        }
        val numerator = amount0.multiply(a).multiply(b)
        val denominator = Q96.multiply(b.subtract(a))
        return numerator.divide(denominator)
    }

    private fun maxLiquidityForAmount1(
        sqrtRatioAX96: BigInteger,
        sqrtRatioBX96: BigInteger,
        amount1: BigInteger,
    ): BigInteger {
        var a = sqrtRatioAX96
        var b = sqrtRatioBX96
        if (a > b) {
            val tmp = a; a = b; b = tmp
        }
        return amount1.multiply(Q96).divide(b.subtract(a))
    }

    fun maxLiquidityForAmounts(
        sqrtRatioCurrentX96: BigInteger,
        sqrtRatioAX96: BigInteger,
        sqrtRatioBX96: BigInteger,
        amount0: BigInteger,
        amount1: BigInteger,
        useFullPrecision: Boolean,
    ): BigInteger {
        var a = sqrtRatioAX96
        var b = sqrtRatioBX96
        if (a > b) {
            val tmp = a; a = b; b = tmp
        }
        val forAmount0: (BigInteger, BigInteger, BigInteger) -> BigInteger =
            if (useFullPrecision) ::maxLiquidityForAmount0Precise else ::maxLiquidityForAmount0Imprecise
        return when {
            sqrtRatioCurrentX96 <= a -> forAmount0(a, b, amount0)
            sqrtRatioCurrentX96 < b -> {
                val liquidity0 = forAmount0(sqrtRatioCurrentX96, b, amount0)
                val liquidity1 = maxLiquidityForAmount1(a, sqrtRatioCurrentX96, amount1)
                if (liquidity0 < liquidity1) liquidity0 else liquidity1
            }
            else -> maxLiquidityForAmount1(a, b, amount1)
        }
    }
}
