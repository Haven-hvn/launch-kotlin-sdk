package studio.zaha.uniswap.flow

import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.helpers.calculateMaximumInput
import studio.zaha.uniswap.helpers.calculateMinimumOutput
import studio.zaha.uniswap.permit2.Permit2BatchSignature
import studio.zaha.uniswap.sdk.BuildCallDataResult
import studio.zaha.uniswap.sdk.BuildSwapCallDataArgs
import studio.zaha.uniswap.sdk.QuoteResponse
import studio.zaha.uniswap.sdk.SwapMeta
import studio.zaha.uniswap.sdk.SwapQuoteParams
import studio.zaha.uniswap.sdk.WalletBatchCall
import studio.zaha.uniswap.swap.SwapIntent
import studio.zaha.uniswap.swap.SwapMode
import studio.zaha.uniswap.swap.SwapRouteHop
import studio.zaha.uniswap.swap.SwapRoutePoolHop
import studio.zaha.uniswap.swap.SwapSide
import studio.zaha.uniswap.swap.resolveSwapIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.math.BigInteger

/** Port of `useSwap`. */

const val DEFAULT_SLIPPAGE_BPS: Int = 50

sealed interface UseSwapParams {
    val route: List<SwapRouteHop>
    val recipient: String?
    val slippageBps: Int?
    val useNativeToken: Boolean?

    data class ExactInput(
        override val route: List<SwapRouteHop>,
        val currency: String,
        val amount: BigInteger,
        override val recipient: String? = null,
        override val slippageBps: Int? = null,
        override val useNativeToken: Boolean? = null,
    ) : UseSwapParams

    data class ExactOutput(
        override val route: List<SwapRouteHop>,
        val currency: String,
        val amount: BigInteger,
        override val recipient: String? = null,
        override val slippageBps: Int? = null,
        override val useNativeToken: Boolean? = null,
    ) : UseSwapParams
}

sealed interface QuoteData {
    val amountIn: BigInteger
    val amountOut: BigInteger
    val timestampMs: Long
    val meta: SwapMeta
    fun requireExactInput(): ExactInputQuoteData
    fun requireExactOutput(): ExactOutputQuoteData

    data class ExactInputQuoteData(
        val quote: QuoteResponse,
        val minAmountOut: BigInteger,
    ) : QuoteData {
        override val amountIn: BigInteger get() = quote.amountIn
        override val amountOut: BigInteger get() = quote.amountOut
        override val timestampMs: Long get() = quote.timestampMs
        override val meta: SwapMeta get() = quote.meta
        override fun requireExactInput(): ExactInputQuoteData = this
        override fun requireExactOutput(): ExactOutputQuoteData =
            throw IllegalStateException("Exact-output quote not available")
    }

    data class ExactOutputQuoteData(
        val quote: QuoteResponse,
        val maxAmountIn: BigInteger,
    ) : QuoteData {
        override val amountIn: BigInteger get() = quote.amountIn
        override val amountOut: BigInteger get() = quote.amountOut
        override val timestampMs: Long get() = quote.timestampMs
        override val meta: SwapMeta get() = quote.meta
        override fun requireExactInput(): ExactInputQuoteData =
            throw IllegalStateException("Exact-input quote not available")
        override fun requireExactOutput(): ExactOutputQuoteData = this
    }
}

enum class SwapStep { QUOTE, APPROVAL, PERMIT2, SWAP, COMPLETED }

class SwapSteps(
    val quoteState: StateFlow<AsyncState<QuoteData>>,
    val approval: TokenApprovalController,
    val permit2: Permit2Controller,
    val transaction: TransactionController,
    private val swapExecutor: suspend () -> String,
    private val batchExecutor: suspend () -> SendBatchTransactionAndConfirmResult,
) {
    suspend fun executeSwap(): String = swapExecutor()
    suspend fun executeSwapBatch(): SendBatchTransactionAndConfirmResult = batchExecutor()
}

class SwapController(
    provider: UniswapSdkProvider,
    chainId: Int,
    private val wallet: Wallet?,
    private val params: UseSwapParams,
    options: HookOptions = HookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val resolvedChainId = sdk.chainId
    private val connectedAddress: String? = wallet?.address
    private val recipient: String? = params.recipient ?: connectedAddress
    private val slippageBps: Int = params.slippageBps ?: sdk.defaultSlippageTolerance
    private val wethAddress = sdk.getContractAddress("weth")
    private val universalRouter = sdk.getContractAddress("universalRouter")

    private val providerRef = provider

    val intent: SwapIntent = resolveSwapIntent(
        route = params.route,
        exactInput = (params as? UseSwapParams.ExactInput)?.let { SwapSide(it.currency, it.amount) },
        exactOutput = (params as? UseSwapParams.ExactOutput)?.let { SwapSide(it.currency, it.amount) },
        useNativeToken = params.useNativeToken,
        wethAddress = wethAddress,
    )

    val meta: SwapMeta = SwapMeta(intent.resolvedCurrencyIn, intent.resolvedCurrencyOut)
    val mode: SwapMode get() = intent.mode

    private val quoteEnabled = options.enabled && intent.exactAmount > BigInteger.ZERO
    private val swapEnabled = quoteEnabled && connectedAddress != null

    val quoteQuery: QueryController<QuoteData> = QueryController(
        scope = effectiveScope,
        enabled = quoteEnabled,
        refetchIntervalMs = options.refetchIntervalMs,
        fetcher = {
            if (intent.exactAmount == BigInteger.ZERO) {
                throw IllegalStateException(
                    "${if (intent.mode == SwapMode.EXACT_OUTPUT) "Output" else "Input"} amount must be greater than zero",
                )
            }
            val quote = sdk.getQuote(buildQuoteParams())
            addQuoteSlippage(quote)
        },
    )

    val quoteState: StateFlow<AsyncState<QuoteData>> get() = quoteQuery.state
    val quote: QuoteData? get() = quoteQuery.state.value.dataOrNull

    private val inputCurrencyForSteps: String = meta.resolvedCurrencyIn
    private val isNativeInput: Boolean =
        inputCurrencyForSteps.equals(Hex.ZERO_ADDRESS, ignoreCase = true)
    private val requiresPermit2: Boolean = !isNativeInput

    val inputToken: TokenController = TokenController(
        provider = provider,
        chainId = resolvedChainId,
        wallet = wallet,
        tokenAddress = inputCurrencyForSteps,
        options = HookOptions(chainId = resolvedChainId, enabled = swapEnabled),
        scope = effectiveScope,
    )

    private var permit2ControllerInstance: Permit2Controller? = null
    private var permit2AmountUsed: BigInteger? = null

    private fun ensurePermit2Controller(amount: BigInteger): Permit2Controller {
        val existing = permit2ControllerInstance
        if (existing != null && permit2AmountUsed == amount) return existing
        existing?.close()
        permit2AmountUsed = amount
        val created = Permit2Controller(
            provider = providerRef,
            chainId = resolvedChainId,
            wallet = wallet,
            tokens = listOf(Permit2Token(inputCurrencyForSteps, amount)),
            spender = universalRouter,
            options = HookOptions(chainId = resolvedChainId, enabled = swapEnabled && requiresPermit2),
            scope = effectiveScope,
        )
        permit2ControllerInstance = created
        return created
    }

    private fun permit2AmountFor(quote: QuoteData?): BigInteger =
        if (intent.mode == SwapMode.EXACT_OUTPUT) {
            (quote as? QuoteData.ExactOutputQuoteData)?.maxAmountIn ?: BigInteger.ZERO
        } else {
            intent.exactAmount
        }

    /** Permit2 controller for the current quote; created lazily once the quote lands. */
    val permit2: Permit2Controller
        get() = ensurePermit2Controller(permit2AmountFor(quote))

    val swapTransaction: TransactionController = TransactionController(
        wallet = wallet,
        chainId = resolvedChainId,
        scope = effectiveScope,
    )

    val steps: SwapSteps
        get() = SwapSteps(
            quoteState = quoteState,
            approval = permit2.approvals[0],
            permit2 = permit2,
            transaction = swapTransaction,
            swapExecutor = { swapExecute() },
            batchExecutor = { swapExecuteBatch() },
        )

    val currentStep: SwapStep
        get() {
            val currentQuote = quote
            if (currentQuote == null || !connectedAddress.isNullOrBlank().not()) return SwapStep.QUOTE
            if (requiresPermit2) {
                val approvalRequired = permit2.approvals[0].isRequired
                if (approvalRequired == null || approvalRequired) return SwapStep.APPROVAL
                val permit2Step = permit2.permit2Step
                if (permit2Step.isRequired && !permit2Step.isSigned) return SwapStep.PERMIT2
            }
            if (swapTransaction.status != TransactionStatus.CONFIRMED) return SwapStep.SWAP
            return SwapStep.COMPLETED
        }

    suspend fun executeAll(): String {
        val signed = permit2.approveAndSign()
        return swapExecute(signed)
    }

    suspend fun executeBatch(): SendBatchTransactionAndConfirmResult = swapExecuteBatch()

    suspend fun swapExecute(signedPermit2: Permit2SignedResult? = null): String {
        val call = buildSwapTransactionCall(signedPermit2)
        val data = call.data ?: throw IllegalStateException("Swap calldata not available")
        return swapTransaction.sendTransaction(
            SendTransactionParams(
                to = call.to!!,
                data = data,
                value = call.value ?: BigInteger.ZERO,
            ),
        )
    }

    suspend fun swapExecuteBatch(): SendBatchTransactionAndConfirmResult {
        if (!swapTransaction.isAtomicBatchSupported) {
            throw IllegalStateException("Atomic batch support is not available.")
        }
        val permit2Amount = permit2AmountFor(quote)
        val signedPermit2 = if (requiresPermit2) {
            permit2.permit2Step.signed ?: permit2.sign()
        } else {
            null
        }
        val approvalCall = if (requiresPermit2) {
            buildRequiredApprovalCall(permit2.approvals[0], inputCurrencyForSteps, permit2Amount)
        } else {
            null
        }
        val swapCall = buildSwapTransactionCall(signedPermit2)
        val result = swapTransaction.sendBatchTransactionAndConfirm(
            SendBatchTransactionParams(
                calls = listOfNotNull(approvalCall, swapCall),
            ),
        )
        if (result.status.status == "success" && approvalCall != null) {
            permit2.approvals[0].refetchAllowance()
        }
        return result
    }

    suspend fun buildSwapTransactionCall(signedPermit2: Permit2SignedResult? = null): WalletBatchCall {
        assertSdkInitialized(sdk)
        assertWalletConnected(connectedAddress)
        val currentQuote = quote ?: throw IllegalStateException("Quote not available")

        val maxSpendAmount = getMaxSpendAmount(currentQuote)
        val inputBalance = inputToken.state.value.dataOrNull?.balance?.raw
        if (inputBalance != null && maxSpendAmount > inputBalance) {
            throw IllegalStateException("Insufficient balance for swap amount")
        }

        val permit2Signed = signedPermit2 ?: permit2.permit2Step.signed
        if (permit2Signed == null && permit2.permit2Step.isRequired) {
            throw IllegalStateException("Permit2 signature required")
        }
        val permit2Signature = (permit2Signed as? Permit2SignedResult.Batch)?.data

        val pools = params.route.map { hop -> sdk.getPool(hop.poolKey) }
        val resolvedRoute = params.route.mapIndexed { index, hop ->
            SwapRoutePoolHop(pool = pools[index], hookData = hop.hookData)
        }

        val swapCallData = buildSwapCallDataForIntent(
            currentQuote, resolvedRoute, recipient ?: connectedAddress!!, permit2Signature,
        )
        return WalletBatchCall(
            to = universalRouter,
            data = swapCallData.calldata,
            value = swapCallData.value.toBigIntegerOrHex(),
        )
    }

    private fun getMaxSpendAmount(currentQuote: QuoteData): BigInteger =
        if (intent.mode == SwapMode.EXACT_OUTPUT) {
            currentQuote.requireExactOutput().maxAmountIn
        } else {
            intent.exactAmount
        }

    private suspend fun buildSwapCallDataForIntent(
        currentQuote: QuoteData,
        resolvedRoute: List<SwapRoutePoolHop>,
        recipientAddress: String,
        permit2Signature: Permit2BatchSignature?,
    ): BuildCallDataResult {
        return if (intent.mode == SwapMode.EXACT_OUTPUT) {
            val exactOutputQuote = currentQuote.requireExactOutput()
            sdk.buildSwapCallData(
                BuildSwapCallDataArgs.ExactOutput(
                    route = resolvedRoute,
                    recipient = recipientAddress,
                    currency = intent.exactCurrency,
                    amount = exactOutputQuote.amountOut,
                    maxAmountIn = exactOutputQuote.maxAmountIn,
                    permit2Signature = permit2Signature,
                    useNativeToken = params.useNativeToken,
                ),
            )
        } else {
            val exactInputQuote = currentQuote.requireExactInput()
            sdk.buildSwapCallData(
                BuildSwapCallDataArgs.ExactInput(
                    route = resolvedRoute,
                    recipient = recipientAddress,
                    currency = intent.exactCurrency,
                    amount = intent.exactAmount,
                    minAmountOut = exactInputQuote.minAmountOut,
                    permit2Signature = permit2Signature,
                    useNativeToken = params.useNativeToken,
                ),
            )
        }
    }

    private fun buildQuoteParams(): SwapQuoteParams =
        if (intent.mode == SwapMode.EXACT_OUTPUT) {
            SwapQuoteParams.ExactOutput(
                route = params.route,
                currency = intent.exactCurrency,
                amount = intent.exactAmount,
                useNativeToken = params.useNativeToken,
            )
        } else {
            SwapQuoteParams.ExactInput(
                route = params.route,
                currency = intent.exactCurrency,
                amount = intent.exactAmount,
                useNativeToken = params.useNativeToken,
            )
        }

    private fun addQuoteSlippage(quote: QuoteResponse): QuoteData =
        if (intent.mode == SwapMode.EXACT_OUTPUT) {
            QuoteData.ExactOutputQuoteData(
                quote = quote,
                maxAmountIn = calculateMaximumInput(quote.amountIn, slippageBps),
            )
        } else {
            QuoteData.ExactInputQuoteData(
                quote = quote,
                minAmountOut = calculateMinimumOutput(quote.amountOut, slippageBps),
            )
        }

    fun reset() {
        permit2ControllerInstance?.reset()
        swapTransaction.reset()
    }

    fun close() {
        quoteQuery.close()
        inputToken.close()
        permit2ControllerInstance?.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}
