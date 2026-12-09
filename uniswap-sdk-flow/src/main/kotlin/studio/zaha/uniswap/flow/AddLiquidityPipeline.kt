package studio.zaha.uniswap.flow

import studio.zaha.uniswap.core.Currency
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.permit2.Permit2BatchSignature
import studio.zaha.uniswap.sdk.BuildCallDataResult
import kotlinx.coroutines.CoroutineScope
import java.math.BigInteger

/** Port of `useAddLiquidityPipeline`. */

enum class AddLiquidityStep { LOADING, APPROVAL0, APPROVAL1, PERMIT2, EXECUTE, COMPLETED }

class ExecuteStep<TArgs>(
    val transaction: TransactionController,
    private val executor: suspend (TArgs) -> String,
    private val batchExecutor: suspend (TArgs) -> SendBatchTransactionAndConfirmResult,
) {
    suspend fun execute(args: TArgs): String = executor(args)
    suspend fun executeBatch(args: TArgs): SendBatchTransactionAndConfirmResult = batchExecutor(args)
}

class AddLiquiditySteps<TArgs>(
    val approvalToken0: TokenApprovalController,
    val approvalToken1: TokenApprovalController,
    val permit2: Permit2Controller,
    val execute: ExecuteStep<TArgs>,
)

class AddLiquidityPipeline<TArgs>(
    provider: UniswapSdkProvider,
    chainId: Int,
    wallet: Wallet?,
    private val currencies: Pair<Currency, Currency>?,
    private val permit2Amounts: Pair<BigInteger, BigInteger>,
    enabled: Boolean,
    private val onSuccess: (() -> Unit)? = null,
    private val buildCalldata: suspend (batchPermit: Permit2BatchSignature?, args: TArgs) -> BuildCallDataResult,
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(chainId)
    private val resolvedChainId = sdk.chainId
    private val positionManager = sdk.getContractAddress("positionManager")

    private val tokenAddresses: Pair<String, String> = if (currencies == null) {
        Hex.ZERO_ADDRESS to Hex.ZERO_ADDRESS
    } else {
        val (c0, c1) = currencies
        val t0 = if (c0.isNative) Hex.ZERO_ADDRESS else c0.wrapped.address
        val t1 = if (c1.isNative) Hex.ZERO_ADDRESS else c1.wrapped.address
        t0 to t1
    }

    val permit2: Permit2Controller = Permit2Controller(
        provider = provider,
        chainId = resolvedChainId,
        wallet = wallet,
        tokens = listOf(
            Permit2Token(tokenAddresses.first, permit2Amounts.first),
            Permit2Token(tokenAddresses.second, permit2Amounts.second),
        ),
        spender = positionManager,
        options = HookOptions(chainId = resolvedChainId, enabled = enabled && currencies != null),
        scope = effectiveScope,
    )

    val transaction: TransactionController = TransactionController(
        wallet = wallet,
        chainId = resolvedChainId,
        scope = effectiveScope,
    )

    val steps: AddLiquiditySteps<TArgs> = AddLiquiditySteps(
        approvalToken0 = permit2.approvals[0],
        approvalToken1 = permit2.approvals[1],
        permit2 = permit2,
        execute = ExecuteStep(
            transaction = transaction,
            executor = { args -> executeWithPermit(args) },
            batchExecutor = { args -> executeBatchWithPermit(args) },
        ),
    )

    val currentStep: AddLiquidityStep
        get() {
            if (currencies == null) return AddLiquidityStep.LOADING
            return when (permit2.currentStep) {
                Permit2Step.APPROVAL0 -> AddLiquidityStep.APPROVAL0
                Permit2Step.APPROVAL1 -> AddLiquidityStep.APPROVAL1
                Permit2Step.PERMIT2 -> AddLiquidityStep.PERMIT2
                Permit2Step.READY -> if (transaction.status != TransactionStatus.CONFIRMED) {
                    AddLiquidityStep.EXECUTE
                } else {
                    AddLiquidityStep.COMPLETED
                }
            }
        }

    suspend fun execute(args: TArgs): String = executeWithPermit(args)

    suspend fun executeAll(args: TArgs): String {
        val signed = permit2.approveAndSign()
        return executeWithPermit(args, signed)
    }

    suspend fun executeBatch(args: TArgs): SendBatchTransactionAndConfirmResult =
        executeBatchWithPermit(args)

    private suspend fun executeWithPermit(args: TArgs, signedPermit2: Permit2SignedResult? = null): String {
        assertSdkInitialized(sdk)
        val permit2Signed = signedPermit2 ?: permit2.permit2Step.signed
        if (permit2.permit2Step.isRequired && permit2Signed == null) {
            throw IllegalStateException("Permit2 signature required")
        }
        val batchPermit = (permit2Signed as? Permit2SignedResult.Batch)?.data
        val (calldata, value) = buildCalldata(batchPermit, args)
        val (hash, _) = transaction.sendTransactionAndConfirm(
            SendTransactionParams(
                to = positionManager,
                data = calldata,
                value = value.toBigIntegerOrHex(),
            ),
        )
        onSuccess?.invoke()
        return hash
    }

    private suspend fun executeBatchWithPermit(
        args: TArgs,
        signedPermit2: Permit2SignedResult? = null,
    ): SendBatchTransactionAndConfirmResult {
        assertSdkInitialized(sdk)
        require(transaction.isAtomicBatchSupported) { "Atomic batch support is not available." }

        var permit2Signed = signedPermit2 ?: permit2.permit2Step.signed
        if (permit2Signed == null && permit2.permit2Step.isRequired) {
            permit2Signed = permit2.sign()
        }
        if (permit2.permit2Step.isRequired && permit2Signed == null) {
            throw IllegalStateException("Permit2 signature required")
        }
        val batchPermit = (permit2Signed as? Permit2SignedResult.Batch)?.data
        val (calldata, value) = buildCalldata(batchPermit, args)

        val approval0Call = buildRequiredApprovalCall(
            permit2.approvals[0], tokenAddresses.first, permit2AmountsValue(0),
        )
        val approval1Call = buildRequiredApprovalCall(
            permit2.approvals[1], tokenAddresses.second, permit2AmountsValue(1),
        )

        val result = transaction.sendBatchTransactionAndConfirm(
            SendBatchTransactionParams(
                calls = listOfNotNull(approval0Call, approval1Call) + WalletBatchCallPosition(
                    to = positionManager,
                    data = calldata,
                    value = value.toBigIntegerOrHex(),
                ),
            ),
        )

        if (result.status.status == "success") {
            if (approval0Call != null) permit2.approvals[0].refetchAllowance()
            if (approval1Call != null) permit2.approvals[1].refetchAllowance()
            onSuccess?.invoke()
        }
        return result
    }

    private fun permit2AmountsValue(index: Int): BigInteger =
        if (index == 0) permit2Amounts.first else permit2Amounts.second

    fun reset() {
        permit2.reset()
        transaction.reset()
    }

    fun close() {
        permit2.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }

    private fun WalletBatchCallPosition(
        to: String,
        data: String,
        value: BigInteger,
    ): studio.zaha.uniswap.sdk.WalletBatchCall =
        studio.zaha.uniswap.sdk.WalletBatchCall(to = to, data = data, value = value)
}

/** BuildCallDataResult.value is hex (PositionManager paths) or decimal (swap path). */
internal fun String.toBigIntegerOrHex(): BigInteger =
    if (startsWith("0x")) BigInteger(removePrefix("0x"), 16) else BigInteger(this)
