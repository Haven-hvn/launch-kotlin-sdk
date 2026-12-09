package studio.zaha.uniswap.swap

import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.v4.Pool
import studio.zaha.uniswap.v4.PoolKey
import java.math.BigInteger

/** Port of `src/utils/swapRoute.ts` + `src/internal/swap.ts`. */

val EMPTY_HOOK_DATA: ByteArray = ByteArray(0)

const val EMPTY_HOOK_DATA_HEX: String = "0x"

data class SwapRouteHop(
    val poolKey: PoolKey,
    val hookData: ByteArray = EMPTY_HOOK_DATA,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SwapRouteHop) return false
        return poolKey == other.poolKey && hookData.contentEquals(other.hookData)
    }

    override fun hashCode(): Int = 31 * poolKey.hashCode() + hookData.contentHashCode()

    constructor(poolKey: PoolKey, hookDataHex: String) : this(poolKey, Hex.hexToBytes(hookDataHex))
}

data class SwapRoutePoolHop(
    val pool: Pool,
    val hookData: ByteArray = EMPTY_HOOK_DATA,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SwapRoutePoolHop) return false
        return pool.poolKey == other.pool.poolKey && hookData.contentEquals(other.hookData)
    }

    override fun hashCode(): Int = 31 * pool.poolKey.hashCode() + hookData.contentHashCode()
}

data class RoutePathKey(
    val intermediateCurrency: String,
    val fee: Int,
    val tickSpacing: Int,
    val hooks: String,
    val hookData: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RoutePathKey) return false
        return intermediateCurrency == other.intermediateCurrency && fee == other.fee &&
            tickSpacing == other.tickSpacing && hooks == other.hooks &&
            hookData.contentEquals(other.hookData)
    }

    override fun hashCode(): Int {
        var result = intermediateCurrency.hashCode()
        result = 31 * result + fee
        result = 31 * result + tickSpacing
        result = 31 * result + hooks.hashCode()
        result = 31 * result + hookData.contentHashCode()
        return result
    }

    fun toAbiTuple(): List<Any?> = listOf(
        intermediateCurrency,
        BigInteger.valueOf(fee.toLong()),
        BigInteger.valueOf(tickSpacing.toLong()),
        hooks,
        hookData,
    )

    /** Quoter PathKey differs from the planner's only in fee width (uint24 vs uint256); encoding is identical. */
    fun toAbiTupleQuoter(): List<Any?> = toAbiTuple()
}

data class ResolvedSwapRoute(
    val path: List<RoutePathKey>,
    val outputCurrency: String,
)

data class ResolvedExactOutputSwapRoute(
    val path: List<RoutePathKey>,
    val inputCurrency: String,
)

fun normalizeHookData(hookData: ByteArray?): ByteArray = hookData ?: EMPTY_HOOK_DATA

fun <T, R> mapRoute(route: List<T>, map: (T, Int) -> R): List<R> {
    require(route.isNotEmpty()) { "Invalid swap route: route must contain at least one hop." }
    return route.mapIndexed { index, hop -> map(hop, index) }
}

fun resolveSwapRouteExactInput(currencyIn: String, route: List<SwapRouteHop>): ResolvedSwapRoute {
    var currentCurrency = currencyIn.lowercase()
    val path = mapRoute(route) { hop, hopIndex ->
        val currency0 = hop.poolKey.currency0.lowercase()
        val currency1 = hop.poolKey.currency1.lowercase()
        val intermediateCurrency: String = when (currentCurrency) {
            currency0 -> hop.poolKey.currency1
            currency1 -> hop.poolKey.currency0
            else -> throw IllegalArgumentException(
                "Invalid swap route: hop ${hopIndex + 1} does not connect to currency $currentCurrency.",
            )
        }
        currentCurrency = intermediateCurrency.lowercase()
        RoutePathKey(
            intermediateCurrency = intermediateCurrency,
            fee = hop.poolKey.fee,
            tickSpacing = hop.poolKey.tickSpacing,
            hooks = hop.poolKey.hooks,
            hookData = normalizeHookData(hop.hookData),
        )
    }
    return ResolvedSwapRoute(path = path, outputCurrency = path.last().intermediateCurrency)
}

fun resolveSwapRoute(currencyIn: String, route: List<SwapRouteHop>): ResolvedSwapRoute =
    resolveSwapRouteExactInput(currencyIn, route)

fun resolveSwapRouteExactOutput(currencyOut: String, route: List<SwapRouteHop>): ResolvedExactOutputSwapRoute {
    var currentCurrency = currencyOut.lowercase()
    val reversedPath = mutableListOf<RoutePathKey>()
    for (reverseHopIndex in route.indices.reversed()) {
        val hop = route[reverseHopIndex]
        val currency0 = hop.poolKey.currency0.lowercase()
        val currency1 = hop.poolKey.currency1.lowercase()
        val previousCurrency: String = when (currentCurrency) {
            currency0 -> hop.poolKey.currency1
            currency1 -> hop.poolKey.currency0
            else -> throw IllegalArgumentException(
                "Invalid swap route: reverse hop ${route.size - reverseHopIndex} " +
                    "does not connect to currency $currentCurrency.",
            )
        }
        reversedPath.add(
            RoutePathKey(
                intermediateCurrency = previousCurrency,
                fee = hop.poolKey.fee,
                tickSpacing = hop.poolKey.tickSpacing,
                hooks = hop.poolKey.hooks,
                hookData = normalizeHookData(hop.hookData),
            ),
        )
        currentCurrency = previousCurrency.lowercase()
    }
    val path = reversedPath.reversed()
    require(path.isNotEmpty()) { "Invalid swap route: route must contain at least one hop." }
    return ResolvedExactOutputSwapRoute(path = path, inputCurrency = currentCurrency)
}

enum class SwapMode { EXACT_INPUT, EXACT_OUTPUT }

data class SwapSide(
    val currency: String,
    val amount: BigInteger,
)

data class SwapIntent(
    val mode: SwapMode,
    val exactCurrency: String,
    val exactAmount: BigInteger,
    val path: List<RoutePathKey>,
    val requestedCurrencyIn: String,
    val requestedCurrencyOut: String,
    val resolvedCurrencyIn: String,
    val resolvedCurrencyOut: String,
)

data class SwapCurrencyMeta(
    val requestedCurrencyIn: String,
    val requestedCurrencyOut: String,
    val resolvedCurrencyIn: String,
    val resolvedCurrencyOut: String,
)

fun routeWithPoolsToSwapRoute(route: List<SwapRoutePoolHop>): List<SwapRouteHop> =
    mapRoute(route) { hop, _ -> SwapRouteHop(poolKey = hop.pool.poolKey, hookData = hop.hookData) }

fun resolveSwapIntent(
    route: List<SwapRouteHop>,
    exactInput: SwapSide?,
    exactOutput: SwapSide?,
    useNativeToken: Boolean?,
    wethAddress: String,
): SwapIntent {
    require(route.isNotEmpty()) { "Invalid swap route: route must contain at least one hop." }
    val nativeAddress = Hex.ZERO_ADDRESS.lowercase()
    val normalizedWeth = wethAddress.lowercase()
    val firstHopPoolKey = route.first().poolKey
    val lastHopPoolKey = route.last().poolKey
    val firstHopSupportsNativeInput =
        firstHopPoolKey.currency0.lowercase() == nativeAddress ||
            firstHopPoolKey.currency1.lowercase() == nativeAddress
    val lastHopSupportsNativeOutput =
        lastHopPoolKey.currency0.lowercase() == nativeAddress ||
            lastHopPoolKey.currency1.lowercase() == nativeAddress

    require(!(exactInput != null && exactOutput != null)) {
        "Conflicting swap parameters: provide exactInput or exactOutput, not both."
    }
    require(exactInput != null || exactOutput != null) {
        "Missing swap parameters: provide either exactInput or exactOutput."
    }

    val mode = if (exactOutput != null) SwapMode.EXACT_OUTPUT else SwapMode.EXACT_INPUT
    val exactSide = exactOutput ?: exactInput!!

    val path: List<RoutePathKey>
    val requestedCurrencyIn: String
    val requestedCurrencyOut: String
    if (mode == SwapMode.EXACT_OUTPUT) {
        val resolution = resolveSwapRouteExactOutput(exactSide.currency, route)
        path = resolution.path
        requestedCurrencyIn = resolution.inputCurrency
        requestedCurrencyOut = exactSide.currency
    } else {
        val resolution = resolveSwapRouteExactInput(exactSide.currency, route)
        path = resolution.path
        requestedCurrencyIn = exactSide.currency
        requestedCurrencyOut = resolution.outputCurrency
    }

    val resolvedCurrencyIn =
        if (useNativeToken == true && requestedCurrencyIn.lowercase() == normalizedWeth &&
            !firstHopSupportsNativeInput
        ) {
            Hex.ZERO_ADDRESS
        } else {
            requestedCurrencyIn
        }
    val resolvedCurrencyOut =
        if (useNativeToken == true && requestedCurrencyOut.lowercase() == normalizedWeth &&
            !lastHopSupportsNativeOutput
        ) {
            Hex.ZERO_ADDRESS
        } else {
            requestedCurrencyOut
        }

    return SwapIntent(
        mode = mode,
        exactCurrency = exactSide.currency,
        exactAmount = exactSide.amount,
        path = path,
        requestedCurrencyIn = requestedCurrencyIn,
        requestedCurrencyOut = requestedCurrencyOut,
        resolvedCurrencyIn = resolvedCurrencyIn,
        resolvedCurrencyOut = resolvedCurrencyOut,
    )
}

fun resolveSwapCurrencyMeta(
    route: List<SwapRouteHop>,
    exactInput: SwapSide?,
    exactOutput: SwapSide?,
    useNativeToken: Boolean?,
    wethAddress: String,
): SwapCurrencyMeta {
    val intent = resolveSwapIntent(route, exactInput, exactOutput, useNativeToken, wethAddress)
    return SwapCurrencyMeta(
        requestedCurrencyIn = intent.requestedCurrencyIn,
        requestedCurrencyOut = intent.requestedCurrencyOut,
        resolvedCurrencyIn = intent.resolvedCurrencyIn,
        resolvedCurrencyOut = intent.resolvedCurrencyOut,
    )
}
