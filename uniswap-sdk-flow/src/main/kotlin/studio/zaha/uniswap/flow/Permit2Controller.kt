package studio.zaha.uniswap.flow

import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.permit2.Permit2BatchSignature
import studio.zaha.uniswap.sdk.PreparePermit2BatchDataArgs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.math.BigInteger

/** Port of `usePermit2`. */

data class Permit2Token(
    val address: String,
    val amount: BigInteger,
)

enum class Permit2SignedKind { NONE, BATCH }

sealed interface Permit2SignedResult {
    val kind: Permit2SignedKind

    data object None : Permit2SignedResult {
        override val kind: Permit2SignedKind = Permit2SignedKind.NONE
    }

    data class Batch(val data: Permit2BatchSignature) : Permit2SignedResult {
        override val kind: Permit2SignedKind = Permit2SignedKind.BATCH
    }
}

data class Permit2SignState(
    val isRequired: Boolean = false,
    val isPending: Boolean = false,
    val isSigned: Boolean = false,
    val error: Throwable? = null,
    val kind: Permit2SignedKind = Permit2SignedKind.NONE,
    val signed: Permit2SignedResult? = null,
)

enum class Permit2Step { APPROVAL0, APPROVAL1, PERMIT2, READY }

private val EMPTY_PERMIT2_TOKEN = Permit2Token(Hex.ZERO_ADDRESS, BigInteger.ZERO)

class Permit2Controller(
    provider: UniswapSdkProvider,
    chainId: Int,
    private val wallet: Wallet?,
    tokens: List<Permit2Token>,
    private val spender: String,
    options: HookOptions = HookOptions(),
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val sdk = provider.getSdk(options.chainId ?: chainId)
    private val resolvedChainId = sdk.chainId
    private val connectedAddress: String? = wallet?.address

    private val token0: Permit2Token = tokens.getOrElse(0) { EMPTY_PERMIT2_TOKEN }
    private val token1: Permit2Token = tokens.getOrElse(1) { EMPTY_PERMIT2_TOKEN }

    private val token0Relevant = isNonNative(token0)
    private val token1Relevant = isNonNative(token1)
    private val relevantCount = (if (token0Relevant) 1 else 0) + (if (token1Relevant) 1 else 0)

    private val signingKind: Permit2SignedKind =
        if (!options.enabled || relevantCount == 0) Permit2SignedKind.NONE else Permit2SignedKind.BATCH

    private val permit2Address = sdk.getContractAddress("permit2")

    val approvals: List<TokenApprovalController> = listOf(
        TokenApprovalController(
            provider = provider,
            chainId = resolvedChainId,
            wallet = wallet,
            token = token0.address,
            spender = permit2Address,
            amount = token0.amount,
            options = HookOptions(chainId = resolvedChainId, enabled = options.enabled && token0Relevant),
            scope = effectiveScope,
        ),
        TokenApprovalController(
            provider = provider,
            chainId = resolvedChainId,
            wallet = wallet,
            token = token1.address,
            spender = permit2Address,
            amount = token1.amount,
            options = HookOptions(chainId = resolvedChainId, enabled = options.enabled && token1Relevant),
            scope = effectiveScope,
        ),
    )

    private data class ApprovalSlot(
        val step: Permit2Step,
        val token: Permit2Token,
        val isRelevant: Boolean,
        val approval: TokenApprovalController,
        val pendingMessage: String,
    )

    private val approvalSlots: List<ApprovalSlot> = listOf(
        ApprovalSlot(Permit2Step.APPROVAL0, token0, token0Relevant, approvals[0], "Awaiting approval status for token0"),
        ApprovalSlot(Permit2Step.APPROVAL1, token1, token1Relevant, approvals[1], "Awaiting approval status for token1"),
    )

    private val inputsKey: String = createInputsKey(
        resolvedChainId, connectedAddress ?: Hex.ZERO_ADDRESS, spender, token0, token1,
    )

    private data class KeyedState<T>(val key: String, val value: T)

    private var signedState: KeyedState<Permit2SignedResult>? = null
    private var signErrorState: KeyedState<Throwable>? = null
    private var pendingSignKey: String? = null

    private val _signState = MutableStateFlow(Permit2SignState())
    val signState: StateFlow<Permit2SignState> = _signState.asStateFlow()

    /** Current signing step snapshot (also exposed via [signState]). */
    val permit2Step: Permit2SignState get() = _signState.value

    val currentStep: Permit2Step
        get() {
            val step = _signState.value
            if (!step.isRequired || step.kind == Permit2SignedKind.NONE) return Permit2Step.READY
            val pendingApproval = approvalSlots.firstOrNull { slot ->
                slot.isRelevant && (slot.approval.isRequired == null || slot.approval.isRequired == true)
            }
            if (pendingApproval != null) return pendingApproval.step
            if (step.isRequired && !step.isSigned) return Permit2Step.PERMIT2
            return Permit2Step.READY
        }

    init {
        refreshSignState()
    }

    private fun refreshSignState() {
        val signed = if (signedState?.key == inputsKey) signedState!!.value else null
        val signError = if (signErrorState?.key == inputsKey) signErrorState!!.value else null
        _signState.value = Permit2SignState(
            isRequired = signingKind != Permit2SignedKind.NONE,
            isPending = pendingSignKey == inputsKey,
            isSigned = signed != null,
            error = signError,
            kind = signingKind,
            signed = signed,
        )
    }

    suspend fun sign(): Permit2SignedResult {
        if (signingKind == Permit2SignedKind.NONE) {
            val result: Permit2SignedResult = Permit2SignedResult.None
            signedState = KeyedState(inputsKey, result)
            refreshSignState()
            return result
        }
        assertWalletConnected(connectedAddress)
        val wallet = wallet ?: throw IllegalStateException("No wallet available")
        try {
            signErrorState = null
            pendingSignKey = inputsKey
            refreshSignState()

            val batchTokens = approvalSlots.filter { it.isRelevant }.map { it.token.address }
            val prepared = sdk.preparePermit2BatchData(
                PreparePermit2BatchDataArgs(
                    tokens = batchTokens,
                    spender = spender,
                    owner = connectedAddress!!,
                ),
            )
            val signature = wallet.signTypedData(
                domain = prepared.toSign.domain,
                types = prepared.toSign.types,
                message = prepared.toSign.message,
            )
            val result: Permit2SignedResult = Permit2SignedResult.Batch(
                prepared.buildPermit2BatchDataWithSignature(signature),
            )
            signedState = KeyedState(inputsKey, result)
            pendingSignKey = null
            refreshSignState()
            return result
        } catch (error: Throwable) {
            signErrorState = KeyedState(inputsKey, error)
            pendingSignKey = null
            refreshSignState()
            throw error
        }
    }

    suspend fun approveAndSign(): Permit2SignedResult {
        if (signingKind == Permit2SignedKind.NONE) {
            return signedState?.value ?: sign()
        }
        for (slot in approvalSlots) {
            approveSlotIfRequired(slot)
        }
        signedState?.value?.let { if (it.kind == Permit2SignedKind.BATCH) return it }
        return sign()
    }

    private suspend fun approveSlotIfRequired(slot: ApprovalSlot) {
        if (!slot.isRelevant) return
        val isRequired = resolveApprovalRequirement(slot)
            ?: throw IllegalStateException(slot.pendingMessage)
        if (isRequired) {
            slot.approval.approve()
        }
    }

    private suspend fun resolveApprovalRequirement(slot: ApprovalSlot): Boolean? {
        slot.approval.isRequired?.let { return it }
        val data = slot.approval.refetchAllowance().dataOrNull ?: return null
        return data < slot.token.amount
    }

    fun reset() {
        signedState = null
        signErrorState = null
        pendingSignKey = null
        refreshSignState()
    }

    fun close() {
        approvals.forEach { it.close() }
        ownedScope?.let { (it.coroutineContext[kotlinx.coroutines.Job])?.cancel() }
    }

    companion object {
        private fun isNonNative(token: Permit2Token): Boolean =
            !token.address.equals(Hex.ZERO_ADDRESS, ignoreCase = true) && token.amount > BigInteger.ZERO

        private fun createInputsKey(
            chainId: Int,
            connectedAddress: String,
            spender: String,
            token0: Permit2Token,
            token1: Permit2Token,
        ): String =
            "$chainId-$connectedAddress-$spender-${token0.address}-${token0.amount}-${token1.address}-${token1.amount}"
    }
}
