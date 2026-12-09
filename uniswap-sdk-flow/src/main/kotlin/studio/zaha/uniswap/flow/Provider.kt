package studio.zaha.uniswap.flow

import studio.zaha.uniswap.eth.EthRpc
import studio.zaha.uniswap.sdk.UniswapSdk
import studio.zaha.uniswap.sdk.UniswapSdkOptions
import studio.zaha.uniswap.sdk.V4Contracts
import java.util.concurrent.ConcurrentHashMap

/** Port of `UniswapSDKProvider` config (src/provider/UniswapSDKProvider.tsx). */
data class UniswapSdkConfig(
    /** Custom contracts per chain, keyed by chainId. */
    val contracts: Map<Int, V4Contracts> = emptyMap(),
    val defaultDeadline: Int? = null,
    val defaultSlippageTolerance: Int? = null,
)

/**
 * Holds per-chain [UniswapSdk] instances, mirroring the React provider:
 * instances are cached by chainId only; the first RPC client observed for a
 * chain is used until the config changes ([updateConfig] clears the cache).
 */
class UniswapSdkProvider(
    config: UniswapSdkConfig = UniswapSdkConfig(),
    private val rpcForChain: (Int) -> EthRpc,
) {
    @Volatile
    var config: UniswapSdkConfig = config
        private set

    private val sdkCache = ConcurrentHashMap<Int, UniswapSdk>()

    fun getSdk(chainId: Int): UniswapSdk {
        sdkCache[chainId]?.let { return it }
        val sdk = UniswapSdk.create(
            rpcForChain(chainId),
            chainId,
            UniswapSdkOptions(
                contracts = config.contracts[chainId],
                defaultDeadline = config.defaultDeadline,
                defaultSlippageTolerance = config.defaultSlippageTolerance,
            ),
        )
        sdkCache[chainId] = sdk
        return sdk
    }

    /** TS-shaped variant: the first public client observed for a chain wins. */
    fun getSdk(chainId: Int, rpc: EthRpc): UniswapSdk {
        sdkCache[chainId]?.let { return it }
        val sdk = UniswapSdk.create(
            rpc,
            chainId,
            UniswapSdkOptions(
                contracts = config.contracts[chainId],
                defaultDeadline = config.defaultDeadline,
                defaultSlippageTolerance = config.defaultSlippageTolerance,
            ),
        )
        sdkCache[chainId] = sdk
        return sdk
    }

    fun updateConfig(newConfig: UniswapSdkConfig) {
        config = newConfig
        sdkCache.clear()
    }

    fun clearCache() {
        sdkCache.clear()
    }
}
