package studio.zaha.uniswap.flow

import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.sdk.UniswapSdk
import studio.zaha.uniswap.swap.SwapMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coroutine port of the `uniswap-sdk-react` hook layer: TanStack-Query-style
 * state (`AsyncState`), hook options, assertions and query keys.
 */

sealed interface AsyncState<out T> {
    data object Loading : AsyncState<Nothing>
    data class Success<T>(val data: T) : AsyncState<T>
    data class Failure(val error: Throwable) : AsyncState<Nothing>

    val dataOrNull: T? get() = (this as? Success<T>)?.data
    val errorOrNull: Throwable? get() = (this as? Failure)?.error
    val isLoading: Boolean get() = this is Loading
    val isSuccess: Boolean get() = this is Success
    val isFailure: Boolean get() = this is Failure
}

/** Common hook options (`UseHookOptions` in TS). `refetchIntervalMs` mirrors `refetchInterval`. */
data class HookOptions(
    val chainId: Int? = null,
    val enabled: Boolean = true,
    val refetchIntervalMs: Long? = null,
)

/** Mutation hook options (`UseMutationHookOptions` in TS). */
data class MutationHookOptions(
    val chainId: Int? = null,
    val onSuccess: (() -> Unit)? = null,
)

fun assertSdkInitialized(sdk: UniswapSdk?) {
    require(sdk != null) {
        "SDK not initialized. Ensure UniswapSdkProvider is mounted and configured."
    }
}

fun assertWalletConnected(address: String?) {
    require(!address.isNullOrBlank()) {
        "No wallet connected. Ensure a wallet is connected before executing transactions."
    }
}

/**
 * A query backed by a [StateFlow], mirroring the subset of TanStack Query's
 * `useQuery` result the TS hooks rely on (data / isLoading / error / refetch),
 * with optional polling via [HookOptions.refetchIntervalMs].
 */
class QueryController<T>(
    private val scope: CoroutineScope,
    private val enabled: Boolean,
    private val refetchIntervalMs: Long?,
    private val fetcher: suspend () -> T,
) {
    private val _state = MutableStateFlow<AsyncState<T>>(AsyncState.Loading)
    val state: StateFlow<AsyncState<T>> = _state.asStateFlow()

    private var pollingJob: Job? = null

    init {
        if (enabled) {
            scope.launch { refetch() }
            refetchIntervalMs?.let { interval ->
                pollingJob = scope.launch {
                    while (true) {
                        delay(interval)
                        refetch()
                    }
                }
            }
        }
    }

    suspend fun refetch(): AsyncState<T> {
        if (!enabled) {
            val current = _state.value
            return current
        }
        if (_state.value !is AsyncState.Success) {
            _state.value = AsyncState.Loading
        }
        val result = try {
            AsyncState.Success(fetcher())
        } catch (error: Throwable) {
            AsyncState.Failure(error)
        }
        _state.value = result
        return result
    }

    fun close() {
        pollingJob?.cancel()
    }
}

/** Query-key factories (port of `src/utils/queryKeys.ts`). */
object QueryKeys {
    const val PACKAGE_KEY: String = "@zahastudio/uniswap-sdk-react"

    object Position {
        val all: List<Any?> = listOf(PACKAGE_KEY, "usePosition")
        fun detail(tokenId: String, chainId: Int? = null): List<Any?> =
            all + listOf(tokenId, chainId)
    }

    object Pool {
        val all: List<Any?> = listOf(PACKAGE_KEY, "usePool")
        fun detail(
            currencyA: String,
            currencyB: String,
            fee: Int,
            tickSpacing: Int? = null,
            hooks: String? = null,
            chainId: Int? = null,
        ): List<Any?> = all + listOf(currencyA, currencyB, fee, tickSpacing, hooks, chainId)
    }

    object Token {
        val all: List<Any?> = listOf(PACKAGE_KEY, "useToken")
        fun detail(tokenAddress: String, account: String? = null, chainId: Int? = null): List<Any?> =
            all + listOf(tokenAddress, account, chainId)
    }

    object Swap {
        val all: List<Any?> = listOf(PACKAGE_KEY, "useSwap")
        fun quote(
            mode: SwapMode,
            exactCurrency: String,
            route: List<studio.zaha.uniswap.swap.SwapRouteHop>,
            exactAmount: java.math.BigInteger,
            slippageBps: Int,
            useNativeToken: Boolean,
            chainId: Int? = null,
        ): List<Any?> {
            val keys = mutableListOf<Any?>(*all.toTypedArray(), "quote", mode, exactCurrency)
            for (hop in route) {
                keys.addAll(
                    listOf(
                        hop.poolKey.currency0,
                        hop.poolKey.currency1,
                        hop.poolKey.fee,
                        hop.poolKey.tickSpacing,
                        hop.poolKey.hooks,
                        Hex.bytesToHex(hop.hookData),
                    ),
                )
            }
            keys.addAll(listOf(exactAmount, slippageBps, useNativeToken, chainId))
            return keys
        }
    }
}

/** viem `formatUnits` port. */
fun formatUnits(value: java.math.BigInteger, decimals: Int): String {
    val negative = value.signum() < 0
    var digits = value.abs().toString()
    if (decimals == 0) return if (negative) "-$digits" else digits
    if (digits.length <= decimals) {
        digits = "0".repeat(decimals - digits.length + 1) + digits
    }
    val intPart = digits.substring(0, digits.length - decimals)
    val fracPart = digits.substring(digits.length - decimals).trimEnd('0')
    if (fracPart.isEmpty()) return if (negative) "-$intPart" else intPart
    val result = "$intPart.$fracPart"
    return if (negative) "-$result" else result
}

internal fun defaultScope(): CoroutineScope =
    CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
