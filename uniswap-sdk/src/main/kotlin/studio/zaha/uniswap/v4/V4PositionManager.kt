package studio.zaha.uniswap.v4

import studio.zaha.uniswap.core.Currency
import studio.zaha.uniswap.core.Percent
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.permit2.Permit2BatchSignature
import java.math.BigInteger

/** Port of `@uniswap/v4-sdk` V4PositionManager calldata builders + Multicall. */

object Multicall {
    private val MULTICALL_TYPES = listOf(AbiType.ArrayT(AbiType.BytesT))

    fun encodeMulticall(calldataList: List<String>): String {
        if (calldataList.size == 1) return calldataList[0]
        return Abi.encodeCall(
            "multicall(bytes[])",
            MULTICALL_TYPES,
            listOf(calldataList.map { Hex.hexToBytes(it) }),
        )
    }
}

data class CallParameters(val calldata: String, val value: String)

data class AddCallParametersOptions(
    val recipient: String? = null,
    val tokenId: BigInteger? = null,
    val deadline: BigInteger,
    val slippageTolerance: Percent,
    val createPool: Boolean = false,
    val sqrtPriceX96: BigInteger? = null,
    val useNative: Currency? = null,
    val batchPermit: Permit2BatchSignature? = null,
    val migrate: Boolean = false,
    val hookData: ByteArray = EMPTY_BYTES,
)

data class RemoveCallParametersOptions(
    val tokenId: String,
    val deadline: BigInteger,
    val slippageTolerance: Percent,
    val liquidityPercentage: Percent,
    val burnToken: Boolean = false,
    val permit: Erc721PermitOptions? = null,
    val hookData: ByteArray = EMPTY_BYTES,
)

data class CollectCallParametersOptions(
    val tokenId: String,
    val recipient: String,
    val deadline: BigInteger,
    val slippageTolerance: Percent,
    val hookData: ByteArray = EMPTY_BYTES,
)

data class Erc721PermitOptions(
    val spender: String,
    val tokenId: BigInteger,
    val deadline: BigInteger,
    val nonce: BigInteger,
    val signature: ByteArray,
)

object V4PositionManager {
    private const val ZERO_LIQUIDITY = "ZERO_LIQUIDITY"
    private const val NO_SQRT_PRICE = "NO_SQRT_PRICE"
    private const val CANNOT_BURN = "CANNOT_BURN"
    private const val NATIVE_NOT_SET = "NATIVE_NOT_SET"

    // Function selectors. PERMIT_BATCH_SELECTOR is the PermitForwarder selector used
    // upstream via ethers' by-selector lookup; ERC721PERMIT_PERMIT_SELECTOR likewise.
    val PERMIT_BATCH_SELECTOR: String =
        Abi.selectorHex("permitBatch(address,((address,uint160,uint48,uint48)[],address,uint256),bytes)")
    val ERC721PERMIT_PERMIT_SELECTOR: String =
        Abi.selectorHex("permit(address,uint256,uint256,uint256,bytes)")

    fun encodeInitializePool(poolKey: PoolKey, sqrtPriceX96: BigInteger): String {
        val types = listOf(PoolKey.abiType, AbiType.UintT(160))
        return Abi.encodeCall(
            "initializePool((address,address,uint24,int24,address),uint160)",
            types,
            listOf(poolKey.toAbiTuple(), sqrtPriceX96),
        )
    }

    fun encodeModifyLiquidities(unlockData: ByteArray, deadline: BigInteger): String =
        Abi.encodeCall(
            "modifyLiquidities(bytes,uint256)",
            listOf(AbiType.BytesT, AbiType.UintT(256)),
            listOf(unlockData, deadline),
        )

    fun encodePermitBatch(
        owner: String,
        permitBatch: Permit2BatchSignature,
    ): String {
        val types = listOf(
            AbiType.AddressT,
            AbiType.TupleT(
                listOf(
                    AbiType.ArrayT(
                        AbiType.TupleT(
                            listOf(
                                AbiType.AddressT, AbiType.UintT(160),
                                AbiType.UintT(48), AbiType.UintT(48),
                            ),
                        ),
                    ),
                    AbiType.AddressT,
                    AbiType.UintT(256),
                ),
            ),
            AbiType.BytesT,
        )
        val batch = permitBatch.permitBatch
        val value = listOf(
            owner,
            listOf(
                batch.details.map { listOf(it.token, it.amount, it.expiration, it.nonce) },
                batch.spender,
                batch.sigDeadline,
            ),
            Hex.hexToBytes(permitBatch.signature),
        )
        return Abi.selectorHex("permitBatch(address,((address,uint160,uint48,uint48)[],address,uint256),bytes)") +
            Hex.bytesToHex(Abi.encode(types, value)).removePrefix("0x")
    }

    fun encodeERC721Permit(
        spender: String,
        tokenId: BigInteger,
        deadline: BigInteger,
        nonce: BigInteger,
        signature: ByteArray,
    ): String = Abi.encodeCall(
        "permit(address,uint256,uint256,uint256,bytes)",
        listOf(AbiType.AddressT, AbiType.UintT(256), AbiType.UintT(256), AbiType.UintT(256), AbiType.BytesT),
        listOf(spender, tokenId, deadline, nonce, signature),
    )

    fun addCallParameters(position: Position, options: AddCallParametersOptions): CallParameters {
        require(position.liquidity > BigInteger.ZERO) { ZERO_LIQUIDITY }
        val isMint = options.recipient != null
        val calldataList = mutableListOf<String>()
        val planner = V4PositionPlanner()

        if (isMint && options.createPool) {
            val sqrtPrice = options.sqrtPriceX96 ?: throw IllegalArgumentException(NO_SQRT_PRICE)
            calldataList.add(encodeInitializePool(position.pool.poolKey, sqrtPrice))
        }

        require(
            position.pool.currency0 === options.useNative ||
                (!position.pool.currency0.isNative && options.useNative == null),
        ) { NATIVE_NOT_SET }

        val (amount0Max, amount1Max) = position.mintAmountsWithSlippage(options.slippageTolerance)

        if (options.batchPermit != null) {
            calldataList.add(encodePermitBatch(options.batchPermit.owner, options.batchPermit))
        }

        if (isMint) {
            planner.addMint(
                position.pool, position.tickLower, position.tickUpper, position.liquidity,
                amount0Max, amount1Max, options.recipient!!, options.hookData,
            )
        } else {
            planner.addIncrease(
                options.tokenId ?: throw IllegalArgumentException("tokenId is required when not minting"),
                position.liquidity, amount0Max, amount1Max, options.hookData,
            )
        }

        var value = Hex.bigintToHex(BigInteger.ZERO)
        if (isMint && options.migrate) {
            if (options.useNative != null) {
                planner.addUnwrap(BigInteger.ZERO)
            }
            planner.addSettle(position.pool.currency0, false)
            planner.addSettle(position.pool.currency1, false)
            planner.addSweep(
                if (options.useNative != null) position.pool.currency0.wrapped else position.pool.currency0,
                options.recipient,
            )
            planner.addSweep(position.pool.currency1, options.recipient)
        } else {
            if (isMint) {
                planner.addSettlePair(position.pool.currency0, position.pool.currency1)
            } else {
                planner.addCloseCurrency(position.pool.currency0)
                planner.addCloseCurrency(position.pool.currency1)
            }
            if (options.useNative != null) {
                value = Hex.bigintToHex(amount0Max)
                planner.addSweep(position.pool.currency0, MSG_SENDER)
            }
        }

        calldataList.add(encodeModifyLiquidities(planner.finalize(), options.deadline))
        return CallParameters(Multicall.encodeMulticall(calldataList), value)
    }

    fun removeCallParameters(position: Position, options: RemoveCallParametersOptions): CallParameters {
        val calldataList = mutableListOf<String>()
        val planner = V4PositionPlanner()
        val tokenId = parseTokenId(options.tokenId)

        if (options.burnToken) {
            require(options.liquidityPercentage.equalTo(Percent(BigInteger.ONE))) { CANNOT_BURN }
            options.permit?.let { permit ->
                calldataList.add(
                    encodeERC721Permit(
                        permit.spender, permit.tokenId, permit.deadline, permit.nonce, permit.signature,
                    ),
                )
            }
            val (amount0Min, amount1Min) = position.burnAmountsWithSlippage(options.slippageTolerance)
            planner.addBurn(tokenId, amount0Min, amount1Min, options.hookData)
        } else {
            val partial = Position(
                pool = position.pool,
                liquidity = options.liquidityPercentage.multiply(
                    studio.zaha.uniswap.core.Fraction(position.liquidity),
                ).quotient,
                tickLower = position.tickLower,
                tickUpper = position.tickUpper,
            )
            require(partial.liquidity > BigInteger.ZERO) { ZERO_LIQUIDITY }
            val (amount0Min, amount1Min) = partial.burnAmountsWithSlippage(options.slippageTolerance)
            planner.addDecrease(tokenId, partial.liquidity, amount0Min, amount1Min, options.hookData)
        }

        planner.addTakePair(position.pool.currency0, position.pool.currency1, MSG_SENDER)
        calldataList.add(encodeModifyLiquidities(planner.finalize(), options.deadline))
        return CallParameters(Multicall.encodeMulticall(calldataList), Hex.bigintToHex(BigInteger.ZERO))
    }

    fun collectCallParameters(position: Position, options: CollectCallParametersOptions): CallParameters {
        val calldataList = mutableListOf<String>()
        val planner = V4PositionPlanner()
        val tokenId = parseTokenId(options.tokenId)
        Hex.checkAddress(options.recipient)
        planner.addDecrease(tokenId, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, options.hookData)
        planner.addTakePair(position.pool.currency0, position.pool.currency1, options.recipient)
        calldataList.add(encodeModifyLiquidities(planner.finalize(), options.deadline))
        return CallParameters(Multicall.encodeMulticall(calldataList), Hex.bigintToHex(BigInteger.ZERO))
    }

    /** v4-sdk `toHex(tokenId)`: accepts decimal or hex strings. */
    fun parseTokenId(tokenId: String): BigInteger =
        if (tokenId.startsWith("0x")) BigInteger(tokenId.removePrefix("0x"), 16) else BigInteger(tokenId)
}
