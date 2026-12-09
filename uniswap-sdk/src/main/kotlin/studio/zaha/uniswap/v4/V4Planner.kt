package studio.zaha.uniswap.v4

import studio.zaha.uniswap.core.Currency
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.Hex
import java.math.BigInteger

/** Port of `@uniswap/v4-sdk` planner (V4Planner + V4PositionPlanner), UR 2.0 flavour. */

const val MSG_SENDER: String = "0x0000000000000000000000000000000000000001"

enum class V4Action(val code: Int) {
    INCREASE_LIQUIDITY(0),
    DECREASE_LIQUIDITY(1),
    MINT_POSITION(2),
    BURN_POSITION(3),
    SWAP_EXACT_IN_SINGLE(6),
    SWAP_EXACT_IN(7),
    SWAP_EXACT_OUT_SINGLE(8),
    SWAP_EXACT_OUT(9),
    SETTLE(11),
    SETTLE_ALL(12),
    SETTLE_PAIR(13),
    TAKE(14),
    TAKE_ALL(15),
    TAKE_PORTION(16),
    TAKE_PAIR(17),
    CLOSE_CURRENCY(18),
    SWEEP(20),
    UNWRAP(22),
}

object V4AbiTypes {
    val POOL_KEY: AbiType = PoolKey.abiType

    /** Planner PathKey: note fee is uint256 here (unlike the Quoter's uint24). */
    val PATH_KEY: AbiType = AbiType.TupleT(
        listOf(
            AbiType.AddressT, AbiType.UintT(256), AbiType.IntT(24),
            AbiType.AddressT, AbiType.BytesT,
        ),
    )

    val SWAP_EXACT_IN: AbiType = AbiType.TupleT(
        listOf(AbiType.AddressT, AbiType.ArrayT(PATH_KEY), AbiType.UintT(128), AbiType.UintT(128)),
    )
    val SWAP_EXACT_OUT: AbiType = AbiType.TupleT(
        listOf(AbiType.AddressT, AbiType.ArrayT(PATH_KEY), AbiType.UintT(128), AbiType.UintT(128)),
    )

    fun actionParamTypes(action: V4Action): List<AbiType> = when (action) {
        V4Action.INCREASE_LIQUIDITY -> listOf(
            AbiType.UintT(256), AbiType.UintT(256), AbiType.UintT(128), AbiType.UintT(128), AbiType.BytesT,
        )
        V4Action.DECREASE_LIQUIDITY -> listOf(
            AbiType.UintT(256), AbiType.UintT(256), AbiType.UintT(128), AbiType.UintT(128), AbiType.BytesT,
        )
        V4Action.MINT_POSITION -> listOf(
            POOL_KEY, AbiType.IntT(24), AbiType.IntT(24), AbiType.UintT(256),
            AbiType.UintT(128), AbiType.UintT(128), AbiType.AddressT, AbiType.BytesT,
        )
        V4Action.BURN_POSITION -> listOf(
            AbiType.UintT(256), AbiType.UintT(128), AbiType.UintT(128), AbiType.BytesT,
        )
        V4Action.SWAP_EXACT_IN, V4Action.SWAP_EXACT_OUT -> listOf(
            if (action == V4Action.SWAP_EXACT_IN) SWAP_EXACT_IN else SWAP_EXACT_OUT,
        )
        V4Action.SETTLE -> listOf(AbiType.AddressT, AbiType.UintT(256), AbiType.BoolT)
        V4Action.SETTLE_ALL -> listOf(AbiType.AddressT, AbiType.UintT(256))
        V4Action.SETTLE_PAIR -> listOf(AbiType.AddressT, AbiType.AddressT)
        V4Action.TAKE -> listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(256))
        V4Action.TAKE_ALL -> listOf(AbiType.AddressT, AbiType.UintT(256))
        V4Action.TAKE_PORTION -> listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(256))
        V4Action.TAKE_PAIR -> listOf(AbiType.AddressT, AbiType.AddressT, AbiType.AddressT)
        V4Action.CLOSE_CURRENCY -> listOf(AbiType.AddressT)
        V4Action.SWEEP -> listOf(AbiType.AddressT, AbiType.AddressT)
        V4Action.UNWRAP -> listOf(AbiType.UintT(256))
        else -> throw IllegalArgumentException("Unsupported planner action: $action")
    }
}

private const val FULL_DELTA_AMOUNT: Long = 0

open class V4Planner {
    private val actionsBytes = mutableListOf<Byte>()
    private val paramsList = mutableListOf<ByteArray>()

    val actionsHex: String get() = Hex.bytesToHex(actionsBytes.toByteArray())
    val params: List<ByteArray> get() = paramsList

    open fun addAction(type: V4Action, parameters: List<Any?>): V4Planner {
        val types = V4AbiTypes.actionParamTypes(type)
        paramsList.add(Abi.encode(types, parameters))
        actionsBytes.add(type.code.toByte())
        return this
    }

    fun addSettle(currency: Currency, payerIsUser: Boolean, amount: BigInteger? = null): V4Planner =
        addAction(
            V4Action.SETTLE,
            listOf(currencyAddress(currency), amount ?: BigInteger.valueOf(FULL_DELTA_AMOUNT), payerIsUser),
        )

    fun addTake(currency: Currency, recipient: String, amount: BigInteger? = null): V4Planner =
        addAction(
            V4Action.TAKE,
            listOf(currencyAddress(currency), recipient, amount ?: BigInteger.valueOf(FULL_DELTA_AMOUNT)),
        )

    fun addUnwrap(amount: BigInteger): V4Planner =
        addAction(V4Action.UNWRAP, listOf(amount))

    /** abi.encode(bytes actions, bytes[] params) */
    fun finalize(): ByteArray = Abi.encode(
        listOf(AbiType.BytesT, AbiType.ArrayT(AbiType.BytesT)),
        listOf(actionsBytes.toByteArray(), paramsList),
    )

    companion object {
        fun currencyAddress(currency: Currency): String =
            if (currency.isNative) Hex.ZERO_ADDRESS else currency.wrapped.address
    }
}

open class V4PositionPlanner : V4Planner() {
    fun addMint(
        pool: Pool,
        tickLower: Int,
        tickUpper: Int,
        liquidity: BigInteger,
        amount0Max: BigInteger,
        amount1Max: BigInteger,
        owner: String,
        hookData: ByteArray = EMPTY_BYTES,
    ) {
        addAction(
            V4Action.MINT_POSITION,
            listOf(
                Pool.getPoolKey(pool.currency0, pool.currency1, pool.fee, pool.tickSpacing, pool.hooks).toAbiTuple(),
                BigInteger.valueOf(tickLower.toLong()),
                BigInteger.valueOf(tickUpper.toLong()),
                liquidity,
                amount0Max,
                amount1Max,
                owner,
                hookData,
            ),
        )
    }

    fun addIncrease(
        tokenId: BigInteger,
        liquidity: BigInteger,
        amount0Max: BigInteger,
        amount1Max: BigInteger,
        hookData: ByteArray = EMPTY_BYTES,
    ) {
        addAction(
            V4Action.INCREASE_LIQUIDITY,
            listOf(tokenId, liquidity, amount0Max, amount1Max, hookData),
        )
    }

    fun addDecrease(
        tokenId: BigInteger,
        liquidity: BigInteger,
        amount0Min: BigInteger,
        amount1Min: BigInteger,
        hookData: ByteArray = EMPTY_BYTES,
    ) {
        addAction(
            V4Action.DECREASE_LIQUIDITY,
            listOf(tokenId, liquidity, amount0Min, amount1Min, hookData),
        )
    }

    fun addBurn(
        tokenId: BigInteger,
        amount0Min: BigInteger,
        amount1Min: BigInteger,
        hookData: ByteArray = EMPTY_BYTES,
    ) {
        addAction(V4Action.BURN_POSITION, listOf(tokenId, amount0Min, amount1Min, hookData))
    }

    fun addSettlePair(currency0: Currency, currency1: Currency) {
        addAction(V4Action.SETTLE_PAIR, listOf(currencyAddress(currency0), currencyAddress(currency1)))
    }

    fun addCloseCurrency(currency: Currency) {
        addAction(V4Action.CLOSE_CURRENCY, listOf(currencyAddress(currency)))
    }

    fun addTakePair(currency0: Currency, currency1: Currency, recipient: String) {
        addAction(
            V4Action.TAKE_PAIR,
            listOf(currencyAddress(currency0), currencyAddress(currency1), recipient),
        )
    }

    fun addSweep(currency: Currency, to: String) {
        addAction(V4Action.SWEEP, listOf(currencyAddress(currency), to))
    }
}

val EMPTY_BYTES: ByteArray = ByteArray(0)
