package studio.zaha.uniswap.sdk

import studio.zaha.uniswap.contracts.Hookmate
import studio.zaha.uniswap.contracts.WethAddresses
import studio.zaha.uniswap.core.Currency
import studio.zaha.uniswap.core.Ether
import studio.zaha.uniswap.core.Percent
import studio.zaha.uniswap.core.Token
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.BlockTag
import studio.zaha.uniswap.eth.EthRpc
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.helpers.assertBasisPoints
import studio.zaha.uniswap.helpers.decodePositionInfo
import studio.zaha.uniswap.helpers.percentFromBips
import studio.zaha.uniswap.permit2.AllowanceTransfer
import studio.zaha.uniswap.permit2.Permit2BatchSignature
import studio.zaha.uniswap.permit2.PermitBatch
import studio.zaha.uniswap.permit2.PermitDetails
import studio.zaha.uniswap.permit2.PermitTypedData
import studio.zaha.uniswap.router.ROUTER_AS_RECIPIENT
import studio.zaha.uniswap.router.RoutePlanner
import studio.zaha.uniswap.swap.RoutePathKey
import studio.zaha.uniswap.swap.SwapIntent
import studio.zaha.uniswap.swap.SwapMode
import studio.zaha.uniswap.swap.SwapRouteHop
import studio.zaha.uniswap.swap.SwapRoutePoolHop
import studio.zaha.uniswap.swap.resolveSwapIntent
import studio.zaha.uniswap.swap.routeWithPoolsToSwapRoute
import studio.zaha.uniswap.v4.AddCallParametersOptions
import studio.zaha.uniswap.v4.CollectCallParametersOptions
import studio.zaha.uniswap.v4.EMPTY_BYTES
import studio.zaha.uniswap.v4.Pool
import studio.zaha.uniswap.v4.PoolKey
import studio.zaha.uniswap.v4.Position
import studio.zaha.uniswap.v4.RemoveCallParametersOptions
import studio.zaha.uniswap.v4.TickMath
import studio.zaha.uniswap.v4.V4Action
import studio.zaha.uniswap.v4.V4Planner
import studio.zaha.uniswap.v4.V4PositionManager
import studio.zaha.uniswap.v4.encodeSqrtRatioX96
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

/** Port of `packages/uniswap-sdk/src/core/sdk.ts` + the utils modules + internal swap glue. */

data class V4Contracts(
    val poolManager: String,
    val positionManager: String,
    val quoter: String,
    val stateView: String,
    val universalRouter: String,
    val permit2: String,
    val weth: String,
)

data class UniswapSdkOptions(
    val contracts: V4Contracts? = null,
    val defaultDeadline: Int? = null,
    val defaultSlippageTolerance: Int? = null,
)

data class SdkInstance(
    val rpc: EthRpc,
    val chainId: Int,
    val contracts: V4Contracts,
    val defaultDeadline: Int,
    val defaultSlippageTolerance: Int,
)

private fun resolveHookmateContracts(chainId: Int): V4Contracts {
    val contracts = Hookmate.getUniswapContracts(chainId)
    return V4Contracts(
        poolManager = contracts.v4.poolManager,
        positionManager = contracts.v4.positionManager,
        quoter = contracts.v4.quoter,
        stateView = contracts.v4.stateView,
        universalRouter = contracts.utility.universalRouter,
        permit2 = contracts.utility.permit2,
        weth = WethAddresses.wethAddress(chainId),
    )
}

fun toHexCalldata(calldata: String): String {
    require(Hex.isHex(calldata)) { "Generated calldata is not valid hex." }
    return calldata
}

/** EIP-5792 wallet call shape (port of `src/utils/eip5792.ts`). */
data class WalletBatchCall(
    val to: String? = null,
    val data: String? = null,
    val value: BigInteger? = null,
)

typealias WalletCapabilities = Map<String, Any?>

object Eip5792 {
    fun isAtomicBatchSupported(capabilities: Any?, chainId: Int? = null): Boolean {
        val atomic = getAtomicCapability(capabilities, chainId) ?: return false
        return atomic["status"] == "supported" || atomic["status"] == "ready"
    }

    private fun getAtomicCapability(capabilities: Any?, chainId: Int?): Map<String, Any?>? {
        if (capabilities !is Map<*, *>) return null
        val direct = capabilities["atomic"]
        if (isAtomicCapability(direct)) return direct as Map<String, Any?>
        if (chainId != null) {
            val chainCapabilities = capabilities[Hex.quantity(BigInteger.valueOf(chainId.toLong()))]
                ?: capabilities[chainId.toString()]
            if (chainCapabilities is Map<*, *> && isAtomicCapability(chainCapabilities["atomic"])) {
                @Suppress("UNCHECKED_CAST")
                return chainCapabilities["atomic"] as Map<String, Any?>
            }
        }
        val globalCapabilities = capabilities["0x0"]
        if (globalCapabilities is Map<*, *> && isAtomicCapability(globalCapabilities["atomic"])) {
            @Suppress("UNCHECKED_CAST")
            return globalCapabilities["atomic"] as Map<String, Any?>
        }
        return null
    }

    private fun isAtomicCapability(value: Any?): Boolean {
        if (value !is Map<*, *>) return false
        return value["status"] == "supported" || value["status"] == "ready" || value["status"] == "unsupported"
    }
}

// ---------------------------------------------------------------------------
// Argument / result types (mirroring src/utils/*)
// ---------------------------------------------------------------------------

data class BuildCallDataResult(val calldata: String, val value: String)

data class SwapMeta(
    val resolvedCurrencyIn: String,
    val resolvedCurrencyOut: String,
)

sealed interface SwapQuoteParams {
    val route: List<SwapRouteHop>
    val useNativeToken: Boolean?

    data class ExactInput(
        override val route: List<SwapRouteHop>,
        val currency: String,
        val amount: BigInteger,
        override val useNativeToken: Boolean? = null,
    ) : SwapQuoteParams

    data class ExactOutput(
        override val route: List<SwapRouteHop>,
        val currency: String,
        val amount: BigInteger,
        override val useNativeToken: Boolean? = null,
    ) : SwapQuoteParams
}

data class QuoteResponse(
    val amountIn: BigInteger,
    val amountOut: BigInteger,
    val timestampMs: Long,
    val meta: SwapMeta,
)

data class TickInfoResponse(
    val liquidityGross: BigInteger,
    val liquidityNet: BigInteger,
    val feeGrowthOutside0X128: BigInteger,
    val feeGrowthOutside1X128: BigInteger,
)

data class Slot0(
    val sqrtPriceX96: BigInteger,
    val tick: Int,
    val protocolFee: Int,
    val lpFee: Int,
)

data class GetPositionInfoResponse(
    val tokenId: String,
    val tickLower: Int,
    val tickUpper: Int,
    val liquidity: BigInteger,
    val poolKey: PoolKey,
    val currentTick: Int,
    val slot0: Slot0,
    val poolLiquidity: BigInteger,
    val poolId: String,
    val currency0: Currency,
    val currency1: Currency,
)

data class GetPositionResponse(
    val position: Position,
    val pool: Pool,
    val currency0: Currency,
    val currency1: Currency,
    val poolId: String,
    val tokenId: String,
    val currentTick: Int,
)

data class GetUncollectedFeesResponse(val amount0: BigInteger, val amount1: BigInteger)

class GetPositionWithFeesResponse(
    val position: Position,
    val pool: Pool,
    val currency0: Currency,
    val currency1: Currency,
    val poolId: String,
    val tokenId: String,
    val currentTick: Int,
    val periphery: Periphery,
) {
    data class Periphery(val uncollectedFees: GetUncollectedFeesResponse)

    constructor(base: GetPositionResponse, uncollectedFees: GetUncollectedFeesResponse) : this(
        position = base.position,
        pool = base.pool,
        currency0 = base.currency0,
        currency1 = base.currency1,
        poolId = base.poolId,
        tokenId = base.tokenId,
        currentTick = base.currentTick,
        periphery = Periphery(uncollectedFees),
    )
}

data class GetPositionOptions(val allowZeroLiquidity: Boolean = false)

sealed interface BuildSwapCallDataArgs {
    val route: List<SwapRoutePoolHop>
    val recipient: String
    val deadlineDuration: Int?
    val permit2Signature: Permit2BatchSignature?
    val useNativeToken: Boolean?

    data class ExactInput(
        override val route: List<SwapRoutePoolHop>,
        override val recipient: String,
        val currency: String,
        val amount: BigInteger,
        val minAmountOut: BigInteger,
        override val deadlineDuration: Int? = null,
        override val permit2Signature: Permit2BatchSignature? = null,
        override val useNativeToken: Boolean? = null,
    ) : BuildSwapCallDataArgs

    data class ExactOutput(
        override val route: List<SwapRoutePoolHop>,
        override val recipient: String,
        val currency: String,
        val amount: BigInteger,
        val maxAmountIn: BigInteger,
        override val deadlineDuration: Int? = null,
        override val permit2Signature: Permit2BatchSignature? = null,
        override val useNativeToken: Boolean? = null,
    ) : BuildSwapCallDataArgs
}

data class BuildAddLiquidityArgs(
    val pool: Pool,
    val recipient: String,
    val amount0: BigInteger? = null,
    val amount1: BigInteger? = null,
    val tickLower: Int? = null,
    val tickUpper: Int? = null,
    val slippageTolerance: Int? = null,
    val deadlineDuration: Int? = null,
    val permit2BatchSignature: Permit2BatchSignature? = null,
)

data class BuildRemoveLiquidityArgs(
    val tokenId: String,
    val liquidityPercentage: Int,
    val slippageTolerance: Int? = null,
    val deadlineDuration: Int? = null,
)

data class BuildCollectFeesArgs(
    val tokenId: String,
    val recipient: String,
    val deadlineDuration: Int? = null,
)

data class PreparePermit2BatchDataArgs(
    val tokens: List<String>,
    val spender: String,
    val owner: String,
    val deadlineDuration: Int? = null,
)

class PreparePermit2BatchDataResult(
    val owner: String,
    val permitBatch: PermitBatch,
    val toSign: ToSign,
) {
    data class ToSign(
        val domain: studio.zaha.uniswap.permit2.Eip712Domain,
        val types: Map<String, List<studio.zaha.uniswap.permit2.TypedDataField>>,
        val values: PermitBatch,
        val primaryType: String = "PermitBatch",
    ) {
        val message: Map<String, Any?> get() = values.toMessageMap()
    }

    fun buildPermit2BatchDataWithSignature(signature: String): Permit2BatchSignature =
        Permit2BatchSignature(owner = owner, permitBatch = permitBatch, signature = signature)
}

// ---------------------------------------------------------------------------
// Caches (module-level in TS; shared across SDK instances)
// ---------------------------------------------------------------------------

private val tokenCache = ConcurrentHashMap<String, Currency>()
private val poolKeyCache = ConcurrentHashMap<String, PoolKey>()

// ---------------------------------------------------------------------------
// Deadline
// ---------------------------------------------------------------------------

fun getDefaultDeadline(instance: SdkInstance, deadlineDuration: Int? = null): BigInteger {
    val resolvedDeadline = deadlineDuration ?: instance.defaultDeadline
    require(resolvedDeadline > 0) {
        "Invalid deadlineDuration: $resolvedDeadline. Must be a positive integer number of seconds."
    }
    return instance.rpc.getBlockTimestamp(BlockTag.Latest) +
        BigInteger.valueOf(resolvedDeadline.toLong())
}

// ---------------------------------------------------------------------------
// Tokens
// ---------------------------------------------------------------------------

fun getTokens(addresses: List<String>, instance: SdkInstance): List<Currency> {
    val resultByAddress = mutableMapOf<String, Currency>()
    val missingAddresses = mutableListOf<String>()
    fun normalize(address: String): String = Hex.normalizeAddress(address)
    fun cacheKey(address: String): String = "token:${instance.chainId}:${normalize(address)}"

    for (address in addresses) {
        if (address.equals(Hex.ZERO_ADDRESS, ignoreCase = true)) {
            val nativeCurrency = Ether.onChain(instance.chainId)
            resultByAddress[normalize(address)] = nativeCurrency
            tokenCache[cacheKey(address)] = nativeCurrency
            continue
        }
        val cachedCurrency = tokenCache[cacheKey(address)]
        if (cachedCurrency != null) {
            resultByAddress[normalize(address)] = cachedCurrency
        } else {
            missingAddresses.add(address)
        }
    }

    if (missingAddresses.isEmpty()) {
        return addresses.map { address ->
            resultByAddress[normalize(address)]
                ?: throw IllegalStateException("Failed to fetch token data for $address")
        }
    }

    val calls = missingAddresses.flatMap { address ->
        listOf(
            EthRpc.RpcCall(address, Abi.encodeCall("symbol()", emptyList(), emptyList())),
            EthRpc.RpcCall(address, Abi.encodeCall("name()", emptyList(), emptyList())),
            EthRpc.RpcCall(address, Abi.encodeCall("decimals()", emptyList(), emptyList())),
        )
    }

    try {
        val results = instance.rpc.multicall(calls, BlockTag.Latest)
        var resultIndex = 0
        for (address in missingAddresses) {
            val symbol = Abi.decode(listOf(AbiType.StringT), Hex.hexToBytes(results[resultIndex++]))[0] as String
            val name = Abi.decode(listOf(AbiType.StringT), Hex.hexToBytes(results[resultIndex++]))[0] as String
            val decimals = Abi.decode(listOf(AbiType.UintT(8)), Hex.hexToBytes(results[resultIndex++]))[0]
                .let { (it as BigInteger).toInt() }
            val token = Token(instance.chainId, address, decimals, symbol, name)
            resultByAddress[normalize(address)] = token
            tokenCache[cacheKey(address)] = token
        }
        return addresses.map { address ->
            resultByAddress[normalize(address)]
                ?: throw IllegalStateException("Failed to fetch token data for $address")
        }
    } catch (err: Exception) {
        throw IllegalStateException("Failed to fetch token data: ${err.message} ")
    }
}

// ---------------------------------------------------------------------------
// Pool
// ---------------------------------------------------------------------------

private val slot0Types = listOf(
    AbiType.UintT(160), AbiType.IntT(24), AbiType.UintT(24), AbiType.UintT(24),
)

private fun decodeSlot0(hex: String): Slot0 {
    val decoded = Abi.decode(slot0Types, Hex.hexToBytes(hex))
    return Slot0(
        sqrtPriceX96 = decoded[0] as BigInteger,
        tick = (decoded[1] as BigInteger).toInt(),
        protocolFee = (decoded[2] as BigInteger).toInt(),
        lpFee = (decoded[3] as BigInteger).toInt(),
    )
}

fun getPool(poolKey: PoolKey, instance: SdkInstance): Pool {
    val tokenInstances = getTokens(
        listOf(poolKey.currency0, poolKey.currency1), instance,
    )
    val poolId = Pool.getPoolId(
        tokenInstances[0], tokenInstances[1],
        poolKey.fee, poolKey.tickSpacing, poolKey.hooks,
    )
    val poolIdBytes = Hex.hexToBytes(poolId)

    val results = instance.rpc.multicall(
        listOf(
            EthRpc.RpcCall(
                instance.contracts.stateView,
                Abi.encodeCall(
                    "getSlot0(bytes32)", listOf(AbiType.BytesNT(32)), listOf(poolIdBytes),
                ),
            ),
            EthRpc.RpcCall(
                instance.contracts.stateView,
                Abi.encodeCall(
                    "getLiquidity(bytes32)", listOf(AbiType.BytesNT(32)), listOf(poolIdBytes),
                ),
            ),
        ),
        BlockTag.Latest,
    )
    if (results.size < 2) throw IllegalStateException("Failed to fetch pool data")

    val slot0 = decodeSlot0(results[0])
    val liquidity = Abi.decode(listOf(AbiType.UintT(128)), Hex.hexToBytes(results[1]))[0] as BigInteger

    return try {
        Pool(
            tokenInstances[0], tokenInstances[1],
            poolKey.fee, poolKey.tickSpacing, poolKey.hooks,
            slot0.sqrtPriceX96, liquidity, slot0.tick,
        )
    } catch (error: Exception) {
        throw IllegalStateException("Error creating pool instance: ${error.message}")
    }
}

fun getPoolKeyFromPoolId(poolId: String, instance: SdkInstance): PoolKey {
    val cacheKey = "poolKey:${instance.chainId}:${poolId.lowercase()}"
    poolKeyCache[cacheKey]?.let { return it }

    val poolId25Bytes = Hex.hexToBytes("0x${poolId.substring(2, 52)}")
    val raw = instance.rpc.ethCall(
        instance.contracts.positionManager,
        Abi.encodeCall(
            "poolKeys(bytes25)", listOf(AbiType.BytesNT(25)), listOf(poolId25Bytes),
        ),
        BlockTag.Latest,
    )
    val decoded = Abi.decode(
        listOf(
            AbiType.AddressT, AbiType.AddressT, AbiType.UintT(24),
            AbiType.IntT(24), AbiType.AddressT,
        ),
        Hex.hexToBytes(raw),
    )
    val poolKey = PoolKey(
        currency0 = decoded[0] as String,
        currency1 = decoded[1] as String,
        fee = (decoded[2] as BigInteger).toInt(),
        tickSpacing = (decoded[3] as BigInteger).toInt(),
        hooks = decoded[4] as String,
    )
    poolKeyCache[cacheKey] = poolKey
    return poolKey
}

// ---------------------------------------------------------------------------
// Tick info
// ---------------------------------------------------------------------------

fun getTickInfo(poolKey: PoolKey, tick: Int, instance: SdkInstance): TickInfoResponse {
    val tokens = getTokens(listOf(poolKey.currency0, poolKey.currency1), instance)
    if (tokens.size < 2) throw IllegalStateException("Failed to fetch token instances")
    val poolId = Pool.getPoolId(tokens[0], tokens[1], poolKey.fee, poolKey.tickSpacing, poolKey.hooks)

    val raw = instance.rpc.ethCall(
        instance.contracts.stateView,
        Abi.encodeCall(
            "getTickInfo(bytes32,int24)",
            listOf(AbiType.BytesNT(32), AbiType.IntT(24)),
            listOf(Hex.hexToBytes(poolId), BigInteger.valueOf(tick.toLong())),
        ),
        BlockTag.Latest,
    )
    val decoded = Abi.decode(
        listOf(AbiType.UintT(128), AbiType.IntT(128), AbiType.UintT(256), AbiType.UintT(256)),
        Hex.hexToBytes(raw),
    )
    return TickInfoResponse(
        liquidityGross = decoded[0] as BigInteger,
        liquidityNet = decoded[1] as BigInteger,
        feeGrowthOutside0X128 = decoded[2] as BigInteger,
        feeGrowthOutside1X128 = decoded[3] as BigInteger,
    )
}

// ---------------------------------------------------------------------------
// Quote
// ---------------------------------------------------------------------------

private val quoterPathKeyType = AbiType.TupleT(
    listOf(
        AbiType.AddressT, AbiType.UintT(24), AbiType.IntT(24),
        AbiType.AddressT, AbiType.BytesT,
    ),
)
private val quoteParamsType = AbiType.TupleT(
    listOf(AbiType.AddressT, AbiType.ArrayT(quoterPathKeyType), AbiType.UintT(128)),
)

fun getQuote(params: SwapQuoteParams, instance: SdkInstance): QuoteResponse {
    try {
        val (exactInputSide, exactOutputSide) = when (params) {
            is SwapQuoteParams.ExactInput ->
                studio.zaha.uniswap.swap.SwapSide(params.currency, params.amount) to null
            is SwapQuoteParams.ExactOutput ->
                null to studio.zaha.uniswap.swap.SwapSide(params.currency, params.amount)
        }
        val intent = resolveSwapIntent(
            route = params.route,
            exactInput = exactInputSide,
            exactOutput = exactOutputSide,
            useNativeToken = params.useNativeToken,
            wethAddress = instance.contracts.weth,
        )

        if (intent.mode == SwapMode.EXACT_OUTPUT) {
            val amountOut = intent.exactAmount
            require(amountOut > BigInteger.ZERO) {
                "Invalid exactOutput.amount: $amountOut. Must be a positive value."
            }
            val raw = simulateQuote(instance, intent, exactOutput = true)
            val amountIn = (Abi.decode(
                listOf(AbiType.UintT(256), AbiType.UintT(256)), Hex.hexToBytes(raw),
            )[0] as BigInteger)
            return QuoteResponse(
                amountIn = amountIn,
                amountOut = amountOut,
                timestampMs = System.currentTimeMillis(),
                meta = SwapMeta(intent.resolvedCurrencyIn, intent.resolvedCurrencyOut),
            )
        }

        val amountIn = intent.exactAmount
        require(amountIn > BigInteger.ZERO) {
            "Invalid exactInput.amount: $amountIn. Must be a positive value."
        }
        val raw = simulateQuote(instance, intent, exactOutput = false)
        val amountOut = (Abi.decode(
            listOf(AbiType.UintT(256), AbiType.UintT(256)), Hex.hexToBytes(raw),
        )[0] as BigInteger)
        return QuoteResponse(
            amountIn = amountIn,
            amountOut = amountOut,
            timestampMs = System.currentTimeMillis(),
            meta = SwapMeta(intent.resolvedCurrencyIn, intent.resolvedCurrencyOut),
        )
    } catch (error: Exception) {
        throw IllegalStateException("Failed to fetch quote: ${error.message}")
    }
}

private fun simulateQuote(instance: SdkInstance, intent: SwapIntent, exactOutput: Boolean): String {
    val functionName = if (exactOutput) "quoteExactOutput" else "quoteExactInput"
    val exactCurrency = if (exactOutput) intent.requestedCurrencyOut else intent.requestedCurrencyIn
    val pathValues = intent.path.map { it.toAbiTuple() }
    return instance.rpc.ethCall(
        instance.contracts.quoter,
        Abi.encodeCall(
            "$functionName((address,(address,uint24,int24,address,bytes)[],uint128))",
            listOf(quoteParamsType),
            listOf(listOf(exactCurrency, pathValues, intent.exactAmount)),
        ),
        BlockTag.Latest,
    )
}

// ---------------------------------------------------------------------------
// Position info / position / fees
// ---------------------------------------------------------------------------

fun getPositionInfo(tokenId: String, instance: SdkInstance): GetPositionInfoResponse {
    val tokenIdBig = BigInteger(tokenId)
    val results = instance.rpc.multicall(
        listOf(
            EthRpc.RpcCall(
                instance.contracts.positionManager,
                Abi.encodeCall(
                    "getPoolAndPositionInfo(uint256)",
                    listOf(AbiType.UintT(256)),
                    listOf(tokenIdBig),
                ),
            ),
            EthRpc.RpcCall(
                instance.contracts.positionManager,
                Abi.encodeCall(
                    "getPositionLiquidity(uint256)",
                    listOf(AbiType.UintT(256)),
                    listOf(tokenIdBig),
                ),
            ),
        ),
        BlockTag.Latest,
    )

    val poolAndInfo = Abi.decode(
        listOf(PoolKey.abiType, AbiType.UintT(256)),
        Hex.hexToBytes(results[0]),
    )
    @Suppress("UNCHECKED_CAST")
    val poolKey = PoolKey.fromAbiTuple(poolAndInfo[0] as List<Any?>)
    val positionInfo = decodePositionInfo(poolAndInfo[1] as BigInteger)
    val liquidity = Abi.decode(listOf(AbiType.UintT(128)), Hex.hexToBytes(results[1]))[0] as BigInteger

    val tokens = getTokens(listOf(poolKey.currency0, poolKey.currency1), instance)
    if (tokens.size < 2) throw IllegalStateException("Failed to fetch token instances")
    val (currency0, currency1) = tokens
    val poolId = Pool.getPoolId(currency0, currency1, poolKey.fee, poolKey.tickSpacing, poolKey.hooks)
    val poolIdBytes = Hex.hexToBytes(poolId)

    val poolResults = instance.rpc.multicall(
        listOf(
            EthRpc.RpcCall(
                instance.contracts.stateView,
                Abi.encodeCall(
                    "getSlot0(bytes32)", listOf(AbiType.BytesNT(32)), listOf(poolIdBytes),
                ),
            ),
            EthRpc.RpcCall(
                instance.contracts.stateView,
                Abi.encodeCall(
                    "getLiquidity(bytes32)", listOf(AbiType.BytesNT(32)), listOf(poolIdBytes),
                ),
            ),
        ),
        BlockTag.Latest,
    )
    val slot0 = decodeSlot0(poolResults[0])
    val poolLiquidity = Abi.decode(listOf(AbiType.UintT(128)), Hex.hexToBytes(poolResults[1]))[0] as BigInteger

    return GetPositionInfoResponse(
        tokenId = tokenId,
        tickLower = positionInfo.tickLower,
        tickUpper = positionInfo.tickUpper,
        liquidity = liquidity,
        poolKey = poolKey,
        currentTick = slot0.tick,
        slot0 = slot0,
        poolLiquidity = poolLiquidity,
        poolId = poolId,
        currency0 = currency0,
        currency1 = currency1,
    )
}

fun buildPositionFromInfo(
    positionInfo: GetPositionInfoResponse,
    options: GetPositionOptions = GetPositionOptions(),
): GetPositionResponse {
    if (positionInfo.liquidity == BigInteger.ZERO && !options.allowZeroLiquidity) {
        throw IllegalStateException("Position has no liquidity")
    }
    val (currency0, currency1) = positionInfo.currency0 to positionInfo.currency1
    val poolKey = positionInfo.poolKey
    val poolId = Pool.getPoolId(
        currency0, currency1, poolKey.fee, poolKey.tickSpacing, poolKey.hooks,
    )
    val pool = Pool(
        currency0, currency1,
        poolKey.fee, poolKey.tickSpacing, poolKey.hooks,
        positionInfo.slot0.sqrtPriceX96,
        positionInfo.poolLiquidity,
        positionInfo.slot0.tick,
    )
    val position = Position(
        pool = pool,
        liquidity = positionInfo.liquidity,
        tickLower = positionInfo.tickLower,
        tickUpper = positionInfo.tickUpper,
    )
    return GetPositionResponse(
        position = position,
        pool = pool,
        currency0 = currency0,
        currency1 = currency1,
        poolId = poolId,
        tokenId = positionInfo.tokenId,
        currentTick = positionInfo.slot0.tick,
    )
}

fun getPosition(
    tokenId: String,
    instance: SdkInstance,
    options: GetPositionOptions = GetPositionOptions(),
): GetPositionResponse = buildPositionFromInfo(getPositionInfo(tokenId, instance), options)

private val Q128: BigInteger = BigInteger.ONE.shiftLeft(128)
private val MASK_256: BigInteger = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE)

fun getUncollectedFees(tokenId: String, instance: SdkInstance): GetUncollectedFeesResponse =
    getUncollectedFeesFromPositionInfo(getPositionInfo(tokenId, instance), instance)

fun getUncollectedFeesFromPositionInfo(
    positionInfo: GetPositionInfoResponse,
    instance: SdkInstance,
): GetUncollectedFeesResponse {
    val salt = Hex.padTo32(Hex.bigintToHex(BigInteger(positionInfo.tokenId)))
    val poolIdBytes = Hex.hexToBytes(positionInfo.poolId)

    val results = instance.rpc.multicall(
        listOf(
            EthRpc.RpcCall(
                instance.contracts.stateView,
                Abi.encodeCall(
                    "getPositionInfo(bytes32,address,int24,int24,bytes32)",
                    listOf(
                        AbiType.BytesNT(32), AbiType.AddressT,
                        AbiType.IntT(24), AbiType.IntT(24), AbiType.BytesNT(32),
                    ),
                    listOf(
                        poolIdBytes,
                        instance.contracts.positionManager,
                        BigInteger.valueOf(positionInfo.tickLower.toLong()),
                        BigInteger.valueOf(positionInfo.tickUpper.toLong()),
                        salt,
                    ),
                ),
            ),
            EthRpc.RpcCall(
                instance.contracts.stateView,
                Abi.encodeCall(
                    "getFeeGrowthInside(bytes32,int24,int24)",
                    listOf(AbiType.BytesNT(32), AbiType.IntT(24), AbiType.IntT(24)),
                    listOf(
                        poolIdBytes,
                        BigInteger.valueOf(positionInfo.tickLower.toLong()),
                        BigInteger.valueOf(positionInfo.tickUpper.toLong()),
                    ),
                ),
            ),
        ),
        BlockTag.Latest,
    )

    val stateViewPositionInfo = Abi.decode(
        listOf(AbiType.UintT(128), AbiType.UintT(256), AbiType.UintT(256)),
        Hex.hexToBytes(results[0]),
    )
    val feeGrowthInside = Abi.decode(
        listOf(AbiType.UintT(256), AbiType.UintT(256)),
        Hex.hexToBytes(results[1]),
    )
    val feeGrowthInside0Last = stateViewPositionInfo[1] as BigInteger
    val feeGrowthInside1Last = stateViewPositionInfo[2] as BigInteger
    val delta0 = (feeGrowthInside[0] as BigInteger).subtract(feeGrowthInside0Last).and(MASK_256)
    val delta1 = (feeGrowthInside[1] as BigInteger).subtract(feeGrowthInside1Last).and(MASK_256)

    return GetUncollectedFeesResponse(
        amount0 = delta0.multiply(positionInfo.liquidity).divide(Q128),
        amount1 = delta1.multiply(positionInfo.liquidity).divide(Q128),
    )
}

fun getPositionWithFees(tokenId: String, instance: SdkInstance): GetPositionWithFeesResponse {
    val positionInfo = getPositionInfo(tokenId, instance)
    val position = buildPositionFromInfo(positionInfo)
    val uncollectedFees = getUncollectedFeesFromPositionInfo(positionInfo, instance)
    return GetPositionWithFeesResponse(position, uncollectedFees)
}

// ---------------------------------------------------------------------------
// Swap calldata
// ---------------------------------------------------------------------------

private sealed interface SwapPlan {
    val paymentAmount: BigInteger
    val unwrapAmountMinimum: BigInteger

    data class ExactInputPlan(
        val amountIn: BigInteger,
        val minAmountOut: BigInteger,
    ) : SwapPlan {
        override val paymentAmount: BigInteger get() = amountIn
        override val unwrapAmountMinimum: BigInteger get() = minAmountOut
    }

    data class ExactOutputPlan(
        val amountOut: BigInteger,
        val maxAmountIn: BigInteger,
    ) : SwapPlan {
        override val paymentAmount: BigInteger get() = maxAmountIn
        override val unwrapAmountMinimum: BigInteger get() = amountOut
    }
}

private fun resolveSwapPlan(intent: SwapIntent, params: BuildSwapCallDataArgs): SwapPlan {
    if (intent.mode == SwapMode.EXACT_OUTPUT) {
        val amount = intent.exactAmount
        val maxAmountIn = (params as? BuildSwapCallDataArgs.ExactOutput)?.maxAmountIn
        require(amount > BigInteger.ZERO) {
            "Invalid exactOutput.amount: $amount. Must be a positive value."
        }
        require(maxAmountIn != null) { "Missing maxAmountIn." }
        require(maxAmountIn > BigInteger.ZERO) {
            "Invalid maxAmountIn: $maxAmountIn. Must be a positive value."
        }
        return SwapPlan.ExactOutputPlan(amountOut = amount, maxAmountIn = maxAmountIn)
    }
    val minAmountOut = (params as? BuildSwapCallDataArgs.ExactInput)?.minAmountOut
    val amount = intent.exactAmount
    require(amount > BigInteger.ZERO) {
        "Invalid exactInput.amount: $amount. Must be a positive value."
    }
    require(minAmountOut != null) { "Missing minAmountOut." }
    require(minAmountOut >= BigInteger.ZERO) {
        "Invalid minAmountOut: $minAmountOut. Must be non-negative."
    }
    return SwapPlan.ExactInputPlan(amountIn = amount, minAmountOut = minAmountOut)
}

private fun getCurrencyFromPool(pool: Pool, address: String): Currency {
    if (pool.poolKey.currency0.equals(address, ignoreCase = true)) return pool.currency0
    if (pool.poolKey.currency1.equals(address, ignoreCase = true)) return pool.currency1
    throw IllegalArgumentException(
        "Invalid swap route: first hop does not include currency ${address.lowercase()}.",
    )
}

fun buildSwapCallData(params: BuildSwapCallDataArgs, instance: SdkInstance): BuildCallDataResult {
    val routeWithPoolKeys = routeWithPoolsToSwapRoute(params.route)
    val (exactInputSide, exactOutputSide, exactCurrency, exactAmount) = when (params) {
        is BuildSwapCallDataArgs.ExactInput -> {
            val side = studio.zaha.uniswap.swap.SwapSide(params.currency, params.amount)
            Quad(side, null, params.currency, params.amount)
        }
        is BuildSwapCallDataArgs.ExactOutput -> {
            val side = studio.zaha.uniswap.swap.SwapSide(params.currency, params.amount)
            Quad(null, side, params.currency, params.amount)
        }
    }
    val intent = resolveSwapIntent(
        route = routeWithPoolKeys,
        exactInput = exactInputSide,
        exactOutput = exactOutputSide,
        useNativeToken = params.useNativeToken,
        wethAddress = instance.contracts.weth,
    )
    val swapPlan = resolveSwapPlan(intent, params)
    val inputPool = params.route.first().pool
    val outputPool = params.route.last().pool

    val inputCurrency = intent.requestedCurrencyIn
    val outputCurrency = intent.requestedCurrencyOut
    val inputCurrencyObject = getCurrencyFromPool(inputPool, inputCurrency)
    val outputCurrencyObject = getCurrencyFromPool(outputPool, outputCurrency)

    val wethAddress = instance.contracts.weth.lowercase()
    val wrapInput = params.useNativeToken == true &&
        inputCurrency.lowercase() == wethAddress
    val unwrapOutput = params.useNativeToken == true &&
        outputCurrency.lowercase() == wethAddress
    val inputIsNative = inputCurrency.equals(Hex.ZERO_ADDRESS, ignoreCase = true)
    val sendsNativeInput = wrapInput || inputIsNative
    val inputCurrencyPaymentAmount = swapPlan.paymentAmount

    val v4Planner = V4Planner()
    val pathValues = intent.path.map { it.toAbiTuple() }
    if (swapPlan is SwapPlan.ExactOutputPlan) {
        v4Planner.addAction(
            V4Action.SWAP_EXACT_OUT,
            listOf(
                listOf(
                    outputCurrency, pathValues,
                    swapPlan.amountOut, swapPlan.maxAmountIn,
                ),
            ),
        )
    } else if (swapPlan is SwapPlan.ExactInputPlan) {
        v4Planner.addAction(
            V4Action.SWAP_EXACT_IN,
            listOf(
                listOf(
                    inputCurrency, pathValues,
                    swapPlan.amountIn, swapPlan.minAmountOut,
                ),
            ),
        )
    }
    v4Planner.addSettle(
        inputCurrencyObject,
        !sendsNativeInput,
        if (sendsNativeInput) inputCurrencyPaymentAmount else null,
    )
    v4Planner.addTake(
        outputCurrencyObject,
        if (unwrapOutput) ROUTER_AS_RECIPIENT else params.recipient,
    )

    val deadline = getDefaultDeadline(instance, params.deadlineDuration)
    val encodedActions = v4Planner.finalize()

    val routePlanner = RoutePlanner()
    params.permit2Signature?.let { signature ->
        routePlanner.addCommand(
            studio.zaha.uniswap.router.CommandType.PERMIT2_PERMIT_BATCH,
            listOf(
                RoutePlanner.permitBatchToAbiValue(signature.permitBatch),
                Hex.hexToBytes(signature.signature),
            ),
        )
    }
    if (wrapInput) {
        routePlanner.addCommand(
            studio.zaha.uniswap.router.CommandType.WRAP_ETH,
            listOf(ROUTER_AS_RECIPIENT, inputCurrencyPaymentAmount),
        )
    }
    routePlanner.addCommand(
        studio.zaha.uniswap.router.CommandType.V4_SWAP,
        listOf(encodedActions),
    )
    if (unwrapOutput) {
        routePlanner.addCommand(
            studio.zaha.uniswap.router.CommandType.UNWRAP_WETH,
            listOf(params.recipient, swapPlan.unwrapAmountMinimum),
        )
    }
    if (swapPlan is SwapPlan.ExactOutputPlan && wrapInput) {
        routePlanner.addCommand(
            studio.zaha.uniswap.router.CommandType.UNWRAP_WETH,
            listOf(params.recipient, BigInteger.ZERO),
        )
    }
    if (swapPlan is SwapPlan.ExactOutputPlan &&
        inputCurrency.equals(Hex.ZERO_ADDRESS, ignoreCase = true)
    ) {
        routePlanner.addCommand(
            studio.zaha.uniswap.router.CommandType.SWEEP,
            listOf(Hex.ZERO_ADDRESS, params.recipient, BigInteger.ZERO),
        )
    }

    val commands = routePlanner.commands
    require(Hex.isHex(Hex.bytesToHex(commands))) { "Invalid encoded route planner commands." }
    val calldata = Abi.encodeCall(
        "execute(bytes,bytes[],uint256)",
        listOf(AbiType.BytesT, AbiType.ArrayT(AbiType.BytesT), AbiType.UintT(256)),
        listOf(commands, routePlanner.inputs.toList(), deadline),
    )
    return BuildCallDataResult(
        calldata = calldata,
        value = if (sendsNativeInput) inputCurrencyPaymentAmount.toString() else "0",
    )
}

private data class Quad(
    val exactInput: studio.zaha.uniswap.swap.SwapSide?,
    val exactOutput: studio.zaha.uniswap.swap.SwapSide?,
    val currency: String,
    val amount: BigInteger,
)

// ---------------------------------------------------------------------------
// Liquidity calldata
// ---------------------------------------------------------------------------

fun buildAddLiquidityCallData(params: BuildAddLiquidityArgs, instance: SdkInstance): BuildCallDataResult {
    val slippageTolerance = params.slippageTolerance ?: instance.defaultSlippageTolerance
    assertBasisPoints(slippageTolerance, "slippageTolerance")
    assertPositiveAmount(params.amount0, "amount0")
    assertPositiveAmount(params.amount1, "amount1")

    val pool = params.pool
    val deadline = getDefaultDeadline(instance, params.deadlineDuration)
    val slippagePercent = percentFromBips(slippageTolerance)
    val createPool = pool.liquidity == BigInteger.ZERO

    val tickLower = params.tickLower ?: studio.zaha.uniswap.v4.nearestUsableTick(studio.zaha.uniswap.v4.TickMath.MIN_TICK, pool.tickSpacing)
    val tickUpper = params.tickUpper ?: studio.zaha.uniswap.v4.nearestUsableTick(studio.zaha.uniswap.v4.TickMath.MAX_TICK, pool.tickSpacing)

    require(tickLower < tickUpper) {
        "tickLower ($tickLower) must be less than tickUpper ($tickUpper)."
    }
    require(tickLower % pool.tickSpacing == 0) {
        "tickLower ($tickLower) is not a multiple of tickSpacing (${pool.tickSpacing})."
    }
    require(tickUpper % pool.tickSpacing == 0) {
        "tickUpper ($tickUpper) is not a multiple of tickSpacing (${pool.tickSpacing})."
    }

    val sqrtPriceX96: BigInteger = if (createPool) {
        require(params.amount0 != null && params.amount1 != null) {
            "Both amount0 and amount1 are required when creating a new pool."
        }
        encodeSqrtRatioX96(params.amount1!!, params.amount0!!)
    } else {
        pool.sqrtRatioX96
    }

    val position = when {
        params.amount0 != null && params.amount1 != null -> Position.fromAmounts(
            pool, tickLower, tickUpper, params.amount0, params.amount1, useFullPrecision = true,
        )
        params.amount0 != null -> Position.fromAmount0(
            pool, tickLower, tickUpper, params.amount0, useFullPrecision = true,
        )
        params.amount1 != null -> Position.fromAmount1(pool, tickLower, tickUpper, params.amount1)
        else -> throw IllegalArgumentException(
            "Invalid input: at least one of amount0 or amount1 must be defined.",
        )
    }

    val result = V4PositionManager.addCallParameters(
        position,
        AddCallParametersOptions(
            recipient = params.recipient,
            deadline = deadline,
            slippageTolerance = slippagePercent,
            createPool = createPool,
            sqrtPriceX96 = sqrtPriceX96,
            useNative = if (pool.currency0.isNative) pool.currency0 else null,
            batchPermit = params.permit2BatchSignature,
        ),
    )
    return BuildCallDataResult(calldata = toHexCalldata(result.calldata), value = result.value)
}

private fun assertPositiveAmount(amount: BigInteger?, label: String) {
    require(amount == null || amount > BigInteger.ZERO) {
        "Invalid $label: $amount. Must be a positive bigint."
    }
}

fun buildRemoveLiquidityCallData(params: BuildRemoveLiquidityArgs, instance: SdkInstance): BuildCallDataResult {
    assertBasisPoints(params.liquidityPercentage, "liquidityPercentage")
    val resolvedSlippage = params.slippageTolerance ?: instance.defaultSlippageTolerance
    assertBasisPoints(resolvedSlippage, "slippageTolerance")

    val positionData = getPosition(params.tokenId, instance)
    val deadline = getDefaultDeadline(instance, params.deadlineDuration)

    val result = V4PositionManager.removeCallParameters(
        positionData.position,
        RemoveCallParametersOptions(
            tokenId = params.tokenId,
            deadline = deadline,
            slippageTolerance = percentFromBips(resolvedSlippage),
            liquidityPercentage = percentFromBips(params.liquidityPercentage),
        ),
    )
    return BuildCallDataResult(calldata = toHexCalldata(result.calldata), value = result.value)
}

fun buildCollectFeesCallData(params: BuildCollectFeesArgs, instance: SdkInstance): BuildCallDataResult {
    val positionData = getPosition(
        params.tokenId, instance, GetPositionOptions(allowZeroLiquidity = true),
    )
    val deadline = getDefaultDeadline(instance, params.deadlineDuration)

    val result = V4PositionManager.collectCallParameters(
        positionData.position,
        CollectCallParametersOptions(
            tokenId = params.tokenId,
            recipient = params.recipient,
            deadline = deadline,
            slippageTolerance = percentFromBips(0),
            hookData = EMPTY_BYTES,
        ),
    )
    return BuildCallDataResult(calldata = toHexCalldata(result.calldata), value = result.value)
}

// ---------------------------------------------------------------------------
// Permit2 batch data
// ---------------------------------------------------------------------------

fun preparePermit2BatchData(params: PreparePermit2BatchDataArgs, instance: SdkInstance): PreparePermit2BatchDataResult {
    val sigDeadline = getDefaultDeadline(instance, params.deadlineDuration)
    val noNativeTokens = params.tokens.filter {
        !it.equals(Hex.ZERO_ADDRESS, ignoreCase = true)
    }

    val nonces: List<BigInteger> = if (noNativeTokens.isEmpty()) {
        emptyList()
    } else {
        val calls = noNativeTokens.map { token ->
            EthRpc.RpcCall(
                instance.contracts.permit2,
                Abi.encodeCall(
                    "allowance(address,address,address)",
                    listOf(AbiType.AddressT, AbiType.AddressT, AbiType.AddressT),
                    listOf(params.owner, token, params.spender),
                ),
            )
        }
        val results = instance.rpc.multicall(calls, BlockTag.Latest)
        results.map { raw ->
            val decoded = Abi.decode(
                listOf(
                    AbiType.TupleT(listOf(AbiType.UintT(160), AbiType.UintT(48), AbiType.UintT(48))),
                ),
                Hex.hexToBytes(raw),
            )
            @Suppress("UNCHECKED_CAST")
            val tuple = decoded[0] as List<Any?>
            tuple[2] as BigInteger
        }
    }

    val details = noNativeTokens.mapIndexed { index, token ->
        PermitDetails(
            token = token,
            amount = studio.zaha.uniswap.core.MaxUint160,
            expiration = sigDeadline,
            nonce = nonces[index],
        )
    }
    val permitBatch = PermitBatch(
        details = details,
        spender = params.spender,
        sigDeadline = sigDeadline,
    )

    val typedData: PermitTypedData = AllowanceTransfer.getPermitData(
        permitBatch, instance.contracts.permit2, instance.chainId,
    )

    return PreparePermit2BatchDataResult(
        owner = params.owner,
        permitBatch = permitBatch,
        toSign = PreparePermit2BatchDataResult.ToSign(
            domain = typedData.domain,
            types = typedData.types,
            values = typedData.values,
        ),
    )
}

// ---------------------------------------------------------------------------
// UniswapSdk facade (port of core/sdk.ts UniswapSDK class)
// ---------------------------------------------------------------------------

class UniswapSdk private constructor(val instance: SdkInstance) {
    val rpc: EthRpc get() = instance.rpc
    val chainId: Int get() = instance.chainId
    val contracts: V4Contracts get() = instance.contracts
    val defaultDeadline: Int get() = instance.defaultDeadline
    val defaultSlippageTolerance: Int get() = instance.defaultSlippageTolerance

    fun getContractAddress(name: String): String {
        val contracts = instance.contracts
        return when (name) {
            "poolManager" -> contracts.poolManager
            "positionManager" -> contracts.positionManager
            "quoter" -> contracts.quoter
            "stateView" -> contracts.stateView
            "universalRouter" -> contracts.universalRouter
            "permit2" -> contracts.permit2
            "weth" -> contracts.weth
            else -> throw IllegalStateException("Contract address for $name not found.")
        }
    }

    fun getPool(poolKey: PoolKey): Pool = getPool(poolKey, instance)

    fun getTokens(addresses: List<String>): List<Currency> = getTokens(addresses, instance)

    fun getQuote(params: SwapQuoteParams): QuoteResponse = getQuote(params, instance)

    fun getTickInfo(poolKey: PoolKey, tick: Int): TickInfoResponse =
        getTickInfo(poolKey, tick, instance)

    fun getPosition(tokenId: String): GetPositionResponse = getPosition(tokenId, instance)

    fun getPositionInfo(tokenId: String): GetPositionInfoResponse =
        getPositionInfo(tokenId, instance)

    fun getUncollectedFees(tokenId: String): GetUncollectedFeesResponse =
        getUncollectedFees(tokenId, instance)

    fun getPositionWithFees(tokenId: String): GetPositionWithFeesResponse =
        getPositionWithFees(tokenId, instance)

    fun buildSwapCallData(args: BuildSwapCallDataArgs): BuildCallDataResult =
        buildSwapCallData(args, instance)

    fun buildAddLiquidityCallData(args: BuildAddLiquidityArgs): BuildCallDataResult =
        buildAddLiquidityCallData(args, instance)

    fun buildRemoveLiquidityCallData(args: BuildRemoveLiquidityArgs): BuildCallDataResult =
        buildRemoveLiquidityCallData(args, instance)

    fun buildCollectFeesCallData(args: BuildCollectFeesArgs): BuildCallDataResult =
        buildCollectFeesCallData(args, instance)

    fun preparePermit2BatchData(args: PreparePermit2BatchDataArgs): PreparePermit2BatchDataResult =
        preparePermit2BatchData(args, instance)

    companion object {
        fun create(rpc: EthRpc, chainId: Int, options: UniswapSdkOptions = UniswapSdkOptions()): UniswapSdk {
            require(chainId > 0) { "Invalid chainId: $chainId. Must be a positive integer." }
            val defaultDeadline = options.defaultDeadline ?: 10 * 60
            require(defaultDeadline > 0) {
                "Invalid defaultDeadline: $defaultDeadline. Must be a positive integer number of seconds."
            }
            val defaultSlippageTolerance = options.defaultSlippageTolerance ?: 50
            assertBasisPoints(defaultSlippageTolerance, "defaultSlippageTolerance")

            val resolvedContracts = options.contracts ?: resolveHookmateContracts(chainId)
            return UniswapSdk(
                SdkInstance(
                    rpc = rpc,
                    chainId = chainId,
                    contracts = resolvedContracts,
                    defaultDeadline = defaultDeadline,
                    defaultSlippageTolerance = defaultSlippageTolerance,
                ),
            )
        }
    }
}
