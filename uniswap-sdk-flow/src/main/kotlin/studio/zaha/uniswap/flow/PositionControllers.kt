package studio.zaha.uniswap.flow

import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.sdk.GetPositionWithFeesResponse
import studio.zaha.uniswap.v4.Pool
import studio.zaha.uniswap.v4.PoolKey
import studio.zaha.uniswap.v4.Position
import studio.zaha.uniswap.v4.TickMath
import studio.zaha.uniswap.v4.nearestUsableTick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.math.BigInteger

/** Ports of `usePoolState`, `usePosition`, `useCreatePosition`,
 * `usePositionIncreaseLiquidity`, `usePositionCollectFees`,
 * `usePositionRemoveLiquidity`. */

data class PoolStateData(val pool: Pool)

class PoolStateController(
    provider: UniswapSdkProvider,
    chainId: Int,
    private val poolKey: PoolKey,
    options: HookOptions = HookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)

    val query: QueryController<PoolStateData> = QueryController(
        scope = effectiveScope,
        enabled = options.enabled,
        refetchIntervalMs = options.refetchIntervalMs,
        fetcher = {
            assertSdkInitialized(sdk)
            PoolStateData(pool = sdk.getPool(poolKey))
        },
    )

    val state: StateFlow<AsyncState<PoolStateData>> get() = query.state
    val pool: Pool? get() = query.state.value.dataOrNull?.pool

    suspend fun refetch(): AsyncState<PoolStateData> = query.refetch()

    fun close() {
        query.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}

class PositionController(
    provider: UniswapSdkProvider,
    chainId: Int,
    private val tokenId: String,
    options: HookOptions = HookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)

    val query: QueryController<GetPositionWithFeesResponse> = QueryController(
        scope = effectiveScope,
        enabled = options.enabled && tokenId.isNotBlank(),
        refetchIntervalMs = options.refetchIntervalMs,
        fetcher = {
            assertSdkInitialized(sdk)
            sdk.getPositionWithFees(tokenId)
        },
    )

    val state: StateFlow<AsyncState<GetPositionWithFeesResponse>> get() = query.state
    val positionData: GetPositionWithFeesResponse? get() = query.state.value.dataOrNull

    suspend fun refetch(): AsyncState<GetPositionWithFeesResponse> = query.refetch()

    fun close() {
        query.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}

data class CalculatedPosition(
    val amount0: BigInteger,
    val amount1: BigInteger,
    val formattedAmount0: String,
    val formattedAmount1: String,
)

data class ResolvedTickRange(val tickLower: Int, val tickUpper: Int)

data class CreatePositionArgs(
    val recipient: String,
    val slippageTolerance: Int? = null,
    val deadlineDuration: Int? = null,
)

class CreatePositionController(
    provider: UniswapSdkProvider,
    chainId: Int,
    private val wallet: Wallet?,
    private val poolKey: PoolKey,
    private val amount0: BigInteger? = null,
    private val amount1: BigInteger? = null,
    private val tickLowerParam: Int? = null,
    private val tickUpperParam: Int? = null,
    private val options: MutationHookOptions = MutationHookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val resolvedChainId = sdk.chainId

    val poolController: PoolStateController = PoolStateController(
        provider = provider,
        chainId = resolvedChainId,
        poolKey = poolKey,
        options = HookOptions(chainId = resolvedChainId),
        scope = effectiveScope,
    )

    val poolState: StateFlow<AsyncState<PoolStateData>> get() = poolController.state

    val tickRange: ResolvedTickRange?
        get() {
            val pool = poolController.pool ?: return null
            return ResolvedTickRange(
                tickLower = tickLowerParam ?: nearestUsableTick(TickMath.MIN_TICK, pool.tickSpacing),
                tickUpper = tickUpperParam ?: nearestUsableTick(TickMath.MAX_TICK, pool.tickSpacing),
            )
        }

    val calculatedPosition: CalculatedPosition?
        get() {
            val pool = poolController.pool ?: return null
            val range = tickRange ?: return null
            val amounts = getPositiveLiquidityAmounts(amount0, amount1) ?: return null
            return try {
                val pos = when {
                    amounts.hasBoth() -> Position.fromAmounts(
                        pool, range.tickLower, range.tickUpper,
                        amounts.amount0!!, amounts.amount1!!, useFullPrecision = true,
                    )
                    amounts.amount0 != null -> Position.fromAmount0(
                        pool, range.tickLower, range.tickUpper,
                        amounts.amount0, useFullPrecision = true,
                    )
                    else -> Position.fromAmount1(
                        pool, range.tickLower, range.tickUpper, amounts.amount1!!,
                    )
                }
                CalculatedPosition(
                    amount0 = pos.amount0.quotient,
                    amount1 = pos.amount1.quotient,
                    formattedAmount0 = pos.amount0.toExact(),
                    formattedAmount1 = pos.amount1.toExact(),
                )
            } catch (_: Throwable) {
                null
            }
        }

    private val providerRef = provider

    private var _pipeline: AddLiquidityPipeline<CreatePositionArgs>? = null

    val pipeline: AddLiquidityPipeline<CreatePositionArgs>
        get() = _pipeline ?: createPipeline().also { _pipeline = it }

    private fun createPipeline(): AddLiquidityPipeline<CreatePositionArgs> {
        val pool = poolController.pool
        return AddLiquidityPipeline(
            provider = providerRef,
            chainId = resolvedChainId,
            wallet = wallet,
            currencies = pool?.let { it.currency0 to it.currency1 },
            permit2Amounts = (calculatedPosition?.amount0 ?: BigInteger.ZERO) to
                (calculatedPosition?.amount1 ?: BigInteger.ZERO),
            enabled = pool != null,
            onSuccess = options.onSuccess,
            buildCalldata = { batchPermit, args ->
                val loadedPool = poolController.pool
                    ?: throw IllegalStateException("Pool not loaded. Wait for pool query to complete before creating a position.")
                val range = tickRange
                    ?: throw IllegalStateException("Tick range not resolved. Wait for pool query to complete.")
                assertSdkInitialized(sdk)
                val amounts = requirePositiveLiquidityAmounts(amount0, amount1)
                sdk.buildAddLiquidityCallData(
                    studio.zaha.uniswap.sdk.BuildAddLiquidityArgs(
                        pool = loadedPool,
                        tickLower = range.tickLower,
                        tickUpper = range.tickUpper,
                        amount0 = amounts.amount0,
                        amount1 = amounts.amount1,
                        recipient = args.recipient,
                        slippageTolerance = args.slippageTolerance,
                        deadlineDuration = args.deadlineDuration,
                        permit2BatchSignature = batchPermit,
                    ),
                )
            },
            scope = effectiveScope,
        )
    }

    val steps: AddLiquiditySteps<CreatePositionArgs> get() = pipeline.steps
    val currentStep: AddLiquidityStep get() = pipeline.currentStep

    suspend fun executeAll(args: CreatePositionArgs): String = pipeline.executeAll(args)
    suspend fun executeBatch(args: CreatePositionArgs): SendBatchTransactionAndConfirmResult =
        pipeline.executeBatch(args)

    fun reset() = pipeline.reset()

    fun close() {
        poolController.close()
        _pipeline?.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }

}

data class IncreaseLiquidityArgs(
    val recipient: String,
    val slippageTolerance: Int? = null,
    val deadlineDuration: Int? = null,
)

class IncreaseLiquidityController(
    provider: UniswapSdkProvider,
    chainId: Int,
    private val wallet: Wallet?,
    tokenId: String,
    private val amount0: BigInteger = BigInteger.ZERO,
    private val amount1: BigInteger = BigInteger.ZERO,
    private val options: MutationHookOptions = MutationHookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val resolvedChainId = sdk.chainId

    val positionController: PositionController = PositionController(
        provider = provider,
        chainId = resolvedChainId,
        tokenId = tokenId,
        options = HookOptions(chainId = resolvedChainId),
        scope = effectiveScope,
    )

    private val providerRef = provider

    private var _pipeline: AddLiquidityPipeline<IncreaseLiquidityArgs>? = null

    val pipeline: AddLiquidityPipeline<IncreaseLiquidityArgs>
        get() = _pipeline ?: createPipeline().also { _pipeline = it }

    private fun createPipeline(): AddLiquidityPipeline<IncreaseLiquidityArgs> {
        val data = positionController.positionData
        return AddLiquidityPipeline(
            provider = providerRef,
            chainId = resolvedChainId,
            wallet = wallet,
            currencies = data?.let { it.currency0 to it.currency1 },
            permit2Amounts = amount0 to amount1,
            enabled = data != null,
            onSuccess = {
                // refetch position, then chain the user callback (TS parity)
                effectiveScope.launch { positionController.refetch() }
                options.onSuccess?.invoke()
            },
            buildCalldata = { batchPermit, args ->
                val loaded = positionController.positionData
                    ?: throw IllegalStateException("Position not loaded. Wait for query to complete before increasing liquidity.")
                assertSdkInitialized(sdk)
                val amounts = requirePositiveLiquidityAmounts(amount0, amount1)
                sdk.buildAddLiquidityCallData(
                    studio.zaha.uniswap.sdk.BuildAddLiquidityArgs(
                        pool = loaded.pool,
                        tickLower = loaded.position.tickLower,
                        tickUpper = loaded.position.tickUpper,
                        amount0 = amounts.amount0,
                        amount1 = amounts.amount1,
                        recipient = args.recipient,
                        slippageTolerance = args.slippageTolerance,
                        deadlineDuration = args.deadlineDuration,
                        permit2BatchSignature = batchPermit,
                    ),
                )
            },
            scope = effectiveScope,
        )
    }

    val steps: AddLiquiditySteps<IncreaseLiquidityArgs> get() = pipeline.steps
    val currentStep: AddLiquidityStep get() = pipeline.currentStep

    suspend fun executeAll(args: IncreaseLiquidityArgs): String = pipeline.executeAll(args)
    suspend fun executeBatch(args: IncreaseLiquidityArgs): SendBatchTransactionAndConfirmResult =
        pipeline.executeBatch(args)

    fun reset() = pipeline.reset()

    fun close() {
        positionController.close()
        _pipeline?.close()
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}

data class CollectFeesArgs(
    val recipient: String,
    val deadlineDuration: Int? = null,
)

class CollectFeesController(
    provider: UniswapSdkProvider,
    chainId: Int,
    wallet: Wallet?,
    private val tokenId: String,
    private val options: MutationHookOptions = MutationHookOptions(),
    private val onInvalidate: ((List<Any?>) -> Unit)? = null,
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val resolvedChainId = sdk.chainId

    val transaction: TransactionController = TransactionController(
        wallet = wallet,
        chainId = resolvedChainId,
        scope = effectiveScope,
    )

    suspend fun execute(args: CollectFeesArgs): String {
        assertSdkInitialized(sdk)
        val positionManager = sdk.getContractAddress("positionManager")
        val (calldata, value) = sdk.buildCollectFeesCallData(
            studio.zaha.uniswap.sdk.BuildCollectFeesArgs(
                tokenId = tokenId,
                recipient = args.recipient,
                deadlineDuration = args.deadlineDuration,
            ),
        )
        val (hash, _) = transaction.sendTransactionAndConfirm(
            SendTransactionParams(
                to = positionManager,
                data = calldata,
                value = value.toBigIntegerOrHex(),
            ),
        )
        onInvalidate?.invoke(QueryKeys.Position.detail(tokenId, resolvedChainId))
        options.onSuccess?.invoke()
        return hash
    }

    fun close() {
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}

data class RemoveLiquidityArgs(
    val liquidityPercentage: Int,
    val slippageTolerance: Int? = null,
    val deadlineDuration: Int? = null,
)

class RemoveLiquidityController(
    provider: UniswapSdkProvider,
    chainId: Int,
    wallet: Wallet?,
    private val tokenId: String,
    private val options: MutationHookOptions = MutationHookOptions(),
    private val onInvalidate: ((List<Any?>) -> Unit)? = null,
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val resolvedChainId = sdk.chainId

    val transaction: TransactionController = TransactionController(
        wallet = wallet,
        chainId = resolvedChainId,
        scope = effectiveScope,
    )

    suspend fun execute(args: RemoveLiquidityArgs): String {
        assertSdkInitialized(sdk)
        val positionManager = sdk.getContractAddress("positionManager")
        val (calldata, value) = sdk.buildRemoveLiquidityCallData(
            studio.zaha.uniswap.sdk.BuildRemoveLiquidityArgs(
                tokenId = tokenId,
                liquidityPercentage = args.liquidityPercentage,
                slippageTolerance = args.slippageTolerance,
                deadlineDuration = args.deadlineDuration,
            ),
        )
        val (hash, _) = transaction.sendTransactionAndConfirm(
            SendTransactionParams(
                to = positionManager,
                data = calldata,
                value = value.toBigIntegerOrHex(),
            ),
        )
        onInvalidate?.invoke(QueryKeys.Position.detail(tokenId, resolvedChainId))
        options.onSuccess?.invoke()
        return hash
    }

    fun close() {
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }
}
