package studio.zaha.uniswap.v4

import studio.zaha.uniswap.core.CurrencyAmount
import studio.zaha.uniswap.core.MaxUint256
import studio.zaha.uniswap.core.Percent
import studio.zaha.uniswap.core.Price
import studio.zaha.uniswap.core.sortsBefore
import java.math.BigInteger

private val Q192: BigInteger = BigInteger.ONE.shiftLeft(192)

fun tickToPrice(baseCurrency: studio.zaha.uniswap.core.Currency, quoteCurrency: studio.zaha.uniswap.core.Currency, tick: Int): Price {
    val sqrtRatioX96 = TickMath.getSqrtRatioAtTick(tick)
    val ratioX192 = sqrtRatioX96.multiply(sqrtRatioX96)
    return if (sortsBefore(baseCurrency, quoteCurrency)) {
        Price(baseCurrency, quoteCurrency, Q192, ratioX192)
    } else {
        Price(baseCurrency, quoteCurrency, ratioX192, Q192)
    }
}

/** Port of `@uniswap/v4-sdk` Position. */
class Position(
    val pool: Pool,
    liquidity: BigInteger,
    val tickLower: Int,
    val tickUpper: Int,
) {
    var liquidity: BigInteger = liquidity
        private set

    init {
        require(tickLower < tickUpper) { "TICK_ORDER" }
        require(tickLower >= TickMath.MIN_TICK && tickLower % pool.tickSpacing == 0) { "TICK_LOWER" }
        require(tickUpper <= TickMath.MAX_TICK && tickUpper % pool.tickSpacing == 0) { "TICK_UPPER" }
    }

    val token0PriceLower: Price get() = tickToPrice(pool.currency0, pool.currency1, tickLower)
    val token0PriceUpper: Price get() = tickToPrice(pool.currency0, pool.currency1, tickUpper)

    val amount0: CurrencyAmount by lazy {
        CurrencyAmount.fromRawAmount(
            pool.currency0,
            when {
                pool.tickCurrent < tickLower -> SqrtPriceMath.getAmount0Delta(
                    TickMath.getSqrtRatioAtTick(tickLower),
                    TickMath.getSqrtRatioAtTick(tickUpper),
                    liquidity, false,
                )
                pool.tickCurrent < tickUpper -> SqrtPriceMath.getAmount0Delta(
                    pool.sqrtRatioX96,
                    TickMath.getSqrtRatioAtTick(tickUpper),
                    liquidity, false,
                )
                else -> BigInteger.ZERO
            },
        )
    }

    val amount1: CurrencyAmount by lazy {
        CurrencyAmount.fromRawAmount(
            pool.currency1,
            when {
                pool.tickCurrent < tickLower -> BigInteger.ZERO
                pool.tickCurrent < tickUpper -> SqrtPriceMath.getAmount1Delta(
                    TickMath.getSqrtRatioAtTick(tickLower),
                    pool.sqrtRatioX96,
                    liquidity, false,
                )
                else -> SqrtPriceMath.getAmount1Delta(
                    TickMath.getSqrtRatioAtTick(tickLower),
                    TickMath.getSqrtRatioAtTick(tickUpper),
                    liquidity, false,
                )
            },
        )
    }

    val mintAmounts: Pair<BigInteger, BigInteger>
        get() = when {
            pool.tickCurrent < tickLower -> SqrtPriceMath.getAmount0Delta(
                TickMath.getSqrtRatioAtTick(tickLower),
                TickMath.getSqrtRatioAtTick(tickUpper),
                liquidity, true,
            ) to BigInteger.ZERO
            pool.tickCurrent < tickUpper -> SqrtPriceMath.getAmount0Delta(
                pool.sqrtRatioX96,
                TickMath.getSqrtRatioAtTick(tickUpper),
                liquidity, true,
            ) to SqrtPriceMath.getAmount1Delta(
                TickMath.getSqrtRatioAtTick(tickLower),
                pool.sqrtRatioX96,
                liquidity, true,
            )
            else -> BigInteger.ZERO to SqrtPriceMath.getAmount1Delta(
                TickMath.getSqrtRatioAtTick(tickLower),
                TickMath.getSqrtRatioAtTick(tickUpper),
                liquidity, true,
            )
        }

    fun ratiosAfterSlippage(slippageTolerance: Percent): Pair<BigInteger, BigInteger> {
        val priceLower = pool.token0Price.asFraction.multiply(Percent(1).subtract(slippageTolerance))
        val priceUpper = pool.token0Price.asFraction.multiply(slippageTolerance.add(Percent(1)))
        var sqrtRatioX96Lower = encodeSqrtRatioX96(priceLower.numerator, priceLower.denominator)
        if (sqrtRatioX96Lower <= TickMath.MIN_SQRT_RATIO) {
            sqrtRatioX96Lower = TickMath.MIN_SQRT_RATIO.add(BigInteger.ONE)
        }
        var sqrtRatioX96Upper = encodeSqrtRatioX96(priceUpper.numerator, priceUpper.denominator)
        if (sqrtRatioX96Upper >= TickMath.MAX_SQRT_RATIO) {
            sqrtRatioX96Upper = TickMath.MAX_SQRT_RATIO.subtract(BigInteger.ONE)
        }
        return sqrtRatioX96Lower to sqrtRatioX96Upper
    }

    fun mintAmountsWithSlippage(slippageTolerance: Percent): Pair<BigInteger, BigInteger> {
        val (sqrtRatioX96Lower, sqrtRatioX96Upper) = ratiosAfterSlippage(slippageTolerance)
        val poolLower = Pool(
            pool.currency0, pool.currency1, pool.fee, pool.tickSpacing, pool.hooks,
            sqrtRatioX96Lower, BigInteger.ZERO, TickMath.getTickAtSqrtRatio(sqrtRatioX96Lower),
        )
        val poolUpper = Pool(
            pool.currency0, pool.currency1, pool.fee, pool.tickSpacing, pool.hooks,
            sqrtRatioX96Upper, BigInteger.ZERO, TickMath.getTickAtSqrtRatio(sqrtRatioX96Upper),
        )
        val amount1 = Position(poolUpper, liquidity, tickLower, tickUpper).mintAmounts.second
        val amount0 = Position(poolLower, liquidity, tickLower, tickUpper).mintAmounts.first
        return amount0 to amount1
    }

    fun burnAmountsWithSlippage(slippageTolerance: Percent): Pair<BigInteger, BigInteger> {
        val (sqrtRatioX96Lower, sqrtRatioX96Upper) = ratiosAfterSlippage(slippageTolerance)
        val poolLower = Pool(
            pool.currency0, pool.currency1, pool.fee, pool.tickSpacing, pool.hooks,
            sqrtRatioX96Lower, BigInteger.ZERO, TickMath.getTickAtSqrtRatio(sqrtRatioX96Lower),
        )
        val poolUpper = Pool(
            pool.currency0, pool.currency1, pool.fee, pool.tickSpacing, pool.hooks,
            sqrtRatioX96Upper, BigInteger.ZERO, TickMath.getTickAtSqrtRatio(sqrtRatioX96Upper),
        )
        val amount0 = Position(poolUpper, liquidity, tickLower, tickUpper).amount0.quotient
        val amount1 = Position(poolLower, liquidity, tickLower, tickUpper).amount1.quotient
        return amount0 to amount1
    }

    companion object {
        fun fromAmounts(
            pool: Pool,
            tickLower: Int,
            tickUpper: Int,
            amount0: BigInteger,
            amount1: BigInteger,
            useFullPrecision: Boolean? = null,
        ): Position = Position(
            pool = pool,
            tickLower = tickLower,
            tickUpper = tickUpper,
            liquidity = LiquidityAmounts.maxLiquidityForAmounts(
                pool.sqrtRatioX96,
                TickMath.getSqrtRatioAtTick(tickLower),
                TickMath.getSqrtRatioAtTick(tickUpper),
                amount0,
                amount1,
                useFullPrecision == true,
            ),
        )

        fun fromAmount0(
            pool: Pool,
            tickLower: Int,
            tickUpper: Int,
            amount0: BigInteger,
            useFullPrecision: Boolean? = null,
        ): Position = fromAmounts(pool, tickLower, tickUpper, amount0, MaxUint256, useFullPrecision)

        fun fromAmount1(pool: Pool, tickLower: Int, tickUpper: Int, amount1: BigInteger): Position =
            fromAmounts(pool, tickLower, tickUpper, MaxUint256, amount1, true)
    }
}
