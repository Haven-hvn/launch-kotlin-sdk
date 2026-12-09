package studio.zaha.uniswap.v4

import studio.zaha.uniswap.core.Currency
import studio.zaha.uniswap.core.Price
import studio.zaha.uniswap.core.sortsBefore
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.eth.Keccak256
import java.math.BigInteger

/** Port of `@uniswap/v4-sdk` PoolKey. */
class PoolKey(
    currency0: String,
    currency1: String,
    val fee: Int,
    val tickSpacing: Int,
    hooks: String,
) {
    val currency0: String = Hex.checksumAddress(currency0)
    val currency1: String = Hex.checksumAddress(currency1)
    val hooks: String = Hex.checksumAddress(hooks)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PoolKey) return false
        return currency0.equals(other.currency0, true) && currency1.equals(other.currency1, true) &&
            fee == other.fee && tickSpacing == other.tickSpacing && hooks.equals(other.hooks, true)
    }

    override fun hashCode(): Int {
        var result = currency0.lowercase().hashCode()
        result = 31 * result + currency1.lowercase().hashCode()
        result = 31 * result + fee
        result = 31 * result + tickSpacing
        result = 31 * result + hooks.lowercase().hashCode()
        return result
    }

    override fun toString(): String =
        "PoolKey(currency0=$currency0, currency1=$currency1, fee=$fee, tickSpacing=$tickSpacing, hooks=$hooks)"
    fun toAbiTuple(): List<Any?> = listOf(
        currency0, currency1, BigInteger.valueOf(fee.toLong()),
        BigInteger.valueOf(tickSpacing.toLong()), hooks,
    )

    companion object {
        val abiType: AbiType = AbiType.TupleT(
            listOf(
                AbiType.AddressT, AbiType.AddressT, AbiType.UintT(24),
                AbiType.IntT(24), AbiType.AddressT,
            ),
        )

        fun fromAbiTuple(tuple: List<Any?>): PoolKey = PoolKey(
            currency0 = tuple[0] as String,
            currency1 = tuple[1] as String,
            fee = (tuple[2] as BigInteger).toInt(),
            tickSpacing = (tuple[3] as BigInteger).toInt(),
            hooks = tuple[4] as String,
        )
    }

    /** bytes32 pool id: keccak256(abi.encode(currency0, currency1, fee, tickSpacing, hooks)). */
    fun poolIdHex(): String {
        val encoded = Abi.encode(
            listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(24), AbiType.IntT(24), AbiType.AddressT),
            toAbiTuple(),
        )
        return Hex.bytesToHex(Keccak256.hash(encoded))
    }
}

const val DYNAMIC_FEE_FLAG: Int = 0x800000

private val Q192: BigInteger = BigInteger.ONE.shiftLeft(192)

/**
 * Port of `@uniswap/v4-sdk` Pool (state + pricing only; the on-chain swap
 * simulation helpers that need a tick data provider are not used by the
 * monorepo and are omitted).
 */
class Pool(
    currencyA: Currency,
    currencyB: Currency,
    val fee: Int,
    val tickSpacing: Int,
    val hooks: String,
    sqrtRatioX96: BigInteger,
    liquidity: BigInteger,
    val tickCurrent: Int,
) {
    val currency0: Currency
    val currency1: Currency
    val sqrtRatioX96: BigInteger = sqrtRatioX96
    val liquidity: BigInteger = liquidity

    /** v3-SDK backwards-compat aliases. */
    val token0: Currency get() = currency0
    val token1: Currency get() = currency1

    val poolKey: PoolKey
    val poolId: String

    init {
        require(Hex.isAddress(hooks)) { "Invalid hook address" }
        require(fee == DYNAMIC_FEE_FLAG || fee < 1_000_000) { "FEE" }
        if (fee == DYNAMIC_FEE_FLAG) {
            require(!hooks.equals(Hex.ZERO_ADDRESS, ignoreCase = true)) {
                "Dynamic fee pool requires a hook"
            }
        }
        val tickCurrentSqrtRatioX96 = TickMath.getSqrtRatioAtTick(tickCurrent)
        val nextTickSqrtRatioX96 = TickMath.getSqrtRatioAtTick(tickCurrent + 1)
        require(
            sqrtRatioX96 >= tickCurrentSqrtRatioX96 && sqrtRatioX96 <= nextTickSqrtRatioX96,
        ) { "PRICE_BOUNDS" }

        val sorted = if (sortsBefore(currencyA, currencyB)) {
            currencyA to currencyB
        } else {
            currencyB to currencyA
        }
        currency0 = sorted.first
        currency1 = sorted.second
        poolKey = getPoolKey(currency0, currency1, fee, tickSpacing, hooks)
        poolId = getPoolId(currency0, currency1, fee, tickSpacing, hooks)
    }

    val chainId: Int get() = currency0.chainId

    val currency0Price: Price by lazy {
        Price(currency0, currency1, Q192, sqrtRatioX96.multiply(sqrtRatioX96))
    }
    val token0Price: Price get() = currency0Price

    val currency1Price: Price by lazy {
        Price(currency1, currency0, sqrtRatioX96.multiply(sqrtRatioX96), Q192)
    }
    val token1Price: Price get() = currency1Price

    fun priceOf(currency: Currency): Price {
        require(involvesCurrency(currency)) { "CURRENCY" }
        return if (currency.equalsCurrency(currency0)) currency0Price else currency1Price
    }

    fun involvesCurrency(currency: Currency): Boolean =
        currency.equalsCurrency(currency0) || currency.equalsCurrency(currency1)

    /** v3-SDK backwards-compat alias. */
    fun involvesToken(currency: Currency): Boolean = involvesCurrency(currency)

    companion object {
        fun getPoolKey(
            currencyA: Currency,
            currencyB: Currency,
            fee: Int,
            tickSpacing: Int,
            hooks: String,
        ): PoolKey {
            require(Hex.isAddress(hooks)) { "Invalid hook address" }
            val sorted = if (sortsBefore(currencyA, currencyB)) {
                currencyA to currencyB
            } else {
                currencyB to currencyA
            }
            return PoolKey(
                currency0 = if (sorted.first.isNative) Hex.ZERO_ADDRESS else sorted.first.wrapped.address,
                currency1 = if (sorted.second.isNative) Hex.ZERO_ADDRESS else sorted.second.wrapped.address,
                fee = fee,
                tickSpacing = tickSpacing,
                hooks = hooks,
            )
        }

        fun getPoolId(
            currencyA: Currency,
            currencyB: Currency,
            fee: Int,
            tickSpacing: Int,
            hooks: String,
        ): String {
            val sorted = if (sortsBefore(currencyA, currencyB)) {
                currencyA to currencyB
            } else {
                currencyB to currencyA
            }
            val key = PoolKey(
                currency0 = if (sorted.first.isNative) Hex.ZERO_ADDRESS else sorted.first.wrapped.address,
                currency1 = if (sorted.second.isNative) Hex.ZERO_ADDRESS else sorted.second.wrapped.address,
                fee = fee,
                tickSpacing = tickSpacing,
                hooks = hooks,
            )
            return key.poolIdHex()
        }
    }
}
