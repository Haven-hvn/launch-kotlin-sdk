package studio.zaha.uniswap.flow

import java.math.BigInteger

/** Port of `hooks/primitives/liquidityAmounts.ts`. */

data class LiquidityAmounts(
    val amount0: BigInteger? = null,
    val amount1: BigInteger? = null,
)

fun getPositiveLiquidityAmounts(amount0: BigInteger?, amount1: BigInteger?): LiquidityAmounts? {
    if (amount0 != null && amount0 > BigInteger.ZERO) {
        return if (amount1 != null && amount1 > BigInteger.ZERO) {
            LiquidityAmounts(amount0, amount1)
        } else {
            LiquidityAmounts(amount0 = amount0)
        }
    }
    if (amount1 != null && amount1 > BigInteger.ZERO) {
        return LiquidityAmounts(amount1 = amount1)
    }
    return null
}

fun requirePositiveLiquidityAmounts(amount0: BigInteger?, amount1: BigInteger?): LiquidityAmounts =
    getPositiveLiquidityAmounts(amount0, amount1)
        ?: throw IllegalArgumentException("At least one liquidity amount must be greater than zero.")

fun LiquidityAmounts.hasBoth(): Boolean = amount0 != null && amount1 != null
