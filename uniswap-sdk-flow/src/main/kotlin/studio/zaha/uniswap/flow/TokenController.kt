package studio.zaha.uniswap.flow

import studio.zaha.uniswap.contracts.getChainById
import studio.zaha.uniswap.eth.Hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.math.BigInteger

/** Port of `useToken`. */
data class TokenDetails(
    val address: String,
    val name: String,
    val symbol: String,
    val decimals: Int,
)

data class TokenBalance(
    val raw: BigInteger,
    val formatted: String,
) {
    constructor(raw: java.math.BigInteger, decimals: Int) : this(raw, formatUnits(raw, decimals))
}

data class TokenData(
    val token: TokenDetails,
    val balance: TokenBalance?,
)

class TokenController(
    provider: UniswapSdkProvider,
    chainId: Int,
    wallet: Wallet?,
    private val tokenAddress: String,
    accountOverride: String? = null,
    options: HookOptions = HookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val rpc = sdk.rpc
    private val account: String? = accountOverride ?: wallet?.address
    private val isNative = tokenAddress.equals(Hex.ZERO_ADDRESS, ignoreCase = true)

    val query: QueryController<TokenData>

    val state: StateFlow<AsyncState<TokenData>> get() = query.state

    init {
        val resolvedChainId = sdk.chainId
        query = QueryController(
            scope = effectiveScope,
            enabled = options.enabled && tokenAddress.isNotBlank(),
            refetchIntervalMs = options.refetchIntervalMs,
            fetcher = {
                val token = resolveTokenDetails(resolvedChainId)
                val balance = account?.let { owner ->
                    val raw = if (isNative) {
                        rpc.getBalance(owner, studio.zaha.uniswap.eth.BlockTag.Latest)
                    } else {
                        Erc20.readBalance(rpc, tokenAddress, owner)
                    }
                    TokenBalance(raw, token.decimals)
                }
                TokenData(token = token, balance = balance)
            },
        )
    }

    private fun resolveTokenDetails(chainId: Int): TokenDetails {
        if (isNative) {
            val chain = getChainById(chainId)
            return TokenDetails(
                address = Hex.ZERO_ADDRESS,
                name = chain.nativeCurrency.name,
                symbol = chain.nativeCurrency.symbol,
                decimals = chain.nativeCurrency.decimals,
            )
        }
        val currency = sdk.getTokens(listOf(tokenAddress)).first()
        return TokenDetails(
            address = tokenAddress,
            name = currency.name ?: "",
            symbol = currency.symbol ?: "",
            decimals = currency.decimals,
        )
    }

    suspend fun refetch(): AsyncState<TokenData> = query.refetch()

    fun close() {
        query.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}
