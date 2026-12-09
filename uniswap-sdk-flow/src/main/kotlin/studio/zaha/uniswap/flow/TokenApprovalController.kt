package studio.zaha.uniswap.flow

import studio.zaha.uniswap.core.MaxUint256
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.sdk.WalletBatchCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.math.BigInteger

/** Port of `useTokenApproval`. */
class TokenApprovalController(
    provider: UniswapSdkProvider,
    chainId: Int,
    wallet: Wallet?,
    private val token: String,
    private val spender: String,
    private val amount: BigInteger,
    ownerOverride: String? = null,
    options: HookOptions = HookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val rpc = sdk.rpc
    private val owner: String? = ownerOverride ?: wallet?.address

    private val isNativeToken = token.equals(Hex.ZERO_ADDRESS, ignoreCase = true)
    private val queryEnabled = options.enabled && !isNativeToken && owner != null && amount > BigInteger.ZERO

    val allowanceQuery: QueryController<BigInteger> = QueryController(
        scope = effectiveScope,
        enabled = queryEnabled,
        refetchIntervalMs = options.refetchIntervalMs,
        fetcher = {
            Erc20.readAllowance(rpc, token, owner!!, spender)
        },
    )

    val allowanceState: StateFlow<AsyncState<BigInteger>> get() = allowanceQuery.state

    /**
     * Whether approval is required: null while the allowance is still loading,
     * false for native tokens / when allowance covers [amount], true otherwise.
     */
    val isRequired: Boolean?
        get() {
            if (!queryEnabled) return false
            val data = allowanceQuery.state.value.dataOrNull ?: return null
            return data < amount
        }

    val transaction: TransactionController = TransactionController(
        wallet = wallet,
        chainId = sdk.chainId,
        scope = effectiveScope,
    )

    fun buildApproveCall(amount: BigInteger = MaxUint256): WalletBatchCall =
        Erc20.buildApproveCall(token, spender, amount)

    suspend fun approve(amount: BigInteger = MaxUint256): String {
        assertWalletConnected(owner)
        val call = buildApproveCall(amount)
        val data = call.data ?: throw IllegalStateException("Approval calldata not available")
        val (hash, _) = transaction.sendTransactionAndConfirm(
            SendTransactionParams(to = call.to!!, data = data, value = call.value ?: BigInteger.ZERO),
        )
        allowanceQuery.refetch()
        return hash
    }

    suspend fun refetchAllowance(): AsyncState<BigInteger> = allowanceQuery.refetch()

    fun close() {
        allowanceQuery.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}

/** Port of `buildRequiredApprovalCall`. */
suspend fun buildRequiredApprovalCall(
    approval: TokenApprovalController,
    token: String,
    amount: BigInteger,
): WalletBatchCall? {
    if (token.equals(Hex.ZERO_ADDRESS, ignoreCase = true) || amount <= BigInteger.ZERO) {
        return null
    }
    var isRequired = approval.isRequired
    if (isRequired == null) {
        val data = approval.refetchAllowance().dataOrNull
            ?: throw IllegalStateException("Awaiting approval status for token $token")
        isRequired = data < amount
    }
    return if (isRequired) approval.buildApproveCall() else null
}
