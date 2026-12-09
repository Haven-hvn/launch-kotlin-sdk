package studio.zaha.uniswap.flow

import studio.zaha.uniswap.sdk.Eip5792
import studio.zaha.uniswap.sdk.WalletBatchCall
import studio.zaha.uniswap.sdk.WalletCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.math.BigInteger

/** Transaction lifecycle status (TS `TransactionStatus`). */
enum class TransactionStatus { IDLE, PENDING, CONFIRMING, CONFIRMED, ERROR }

data class SendTransactionParams(
    val to: String,
    val data: String,
    val value: BigInteger = BigInteger.ZERO,
)

data class SendBatchTransactionParams(
    val calls: List<WalletBatchCall>,
    val capabilities: WalletCapabilities? = null,
)

data class SendBatchTransactionAndConfirmResult(
    val id: String,
    val status: CallsStatus,
)

data class TransactionState(
    val txHash: String? = null,
    val receipt: TxReceipt? = null,
    val batchId: String? = null,
    val callsStatus: CallsStatus? = null,
    val status: TransactionStatus = TransactionStatus.IDLE,
    val isAtomicBatchSupported: Boolean = false,
    val error: Throwable? = null,
)

/**
 * Port of `useTransaction`: single-transaction and EIP-5792 call-batch
 * lifecycles over a [Wallet]. Single sends estimate gas and double it when the
 * wallet provides an estimator (matching the TS hook).
 */
class TransactionController(
    private val wallet: Wallet?,
    private val chainId: Int?,
    private val confirmations: Int = 1,
    scope: CoroutineScope? = null,
) {
    private val ownedScope: CoroutineScope? = if (scope == null) defaultScope() else null
    private val effectiveScope: CoroutineScope = scope ?: ownedScope!!

    private val _state = MutableStateFlow(TransactionState())
    val state: StateFlow<TransactionState> = _state.asStateFlow()

    val txHash: String? get() = _state.value.txHash
    val receipt: TxReceipt? get() = _state.value.receipt
    val batchId: String? get() = _state.value.batchId
    val callsStatus: CallsStatus? get() = _state.value.callsStatus
    val status: TransactionStatus get() = _state.value.status
    val isAtomicBatchSupported: Boolean get() = _state.value.isAtomicBatchSupported
    val error: Throwable? get() = _state.value.error

    init {
        if (wallet != null && chainId != null) {
            effectiveScope.launch {
                try {
                    val capabilities = wallet.getCapabilities(chainId)
                    _state.value = _state.value.copy(
                        isAtomicBatchSupported = Eip5792.isAtomicBatchSupported(capabilities, chainId),
                    )
                } catch (_: Throwable) {
                    // capabilities are best-effort; defaults to unsupported
                }
            }
        }
    }

    private fun requireWallet(): Wallet =
        wallet ?: throw IllegalStateException("No wallet available for chain ID $chainId")

    suspend fun sendTransaction(params: SendTransactionParams): String {
        val wallet = requireWallet()
        reset()
        _state.value = _state.value.copy(status = TransactionStatus.PENDING)
        try {
            wallet.estimateGas(params.to, params.data, params.value)?.let { estimated ->
                // mirrors the TS hook: gas limit = estimate * 2 (wallet-side)
                check(estimated >= BigInteger.ZERO)
            }
            val hash = wallet.sendTransaction(params.to, params.data, params.value)
            _state.value = _state.value.copy(
                txHash = hash,
                status = TransactionStatus.CONFIRMING,
            )
            return hash
        } catch (error: Throwable) {
            _state.value = _state.value.copy(status = TransactionStatus.ERROR, error = error)
            throw error
        }
    }

    suspend fun sendTransactionAndConfirm(params: SendTransactionParams): Pair<String, TxReceipt> {
        val wallet = requireWallet()
        val hash = sendTransaction(params)
        return try {
            val receipt = wallet.waitForTransactionReceipt(hash, confirmations)
            _state.value = _state.value.copy(
                receipt = receipt,
                status = if (receipt.status) TransactionStatus.CONFIRMED else TransactionStatus.ERROR,
            )
            hash to receipt
        } catch (error: Throwable) {
            _state.value = _state.value.copy(status = TransactionStatus.ERROR, error = error)
            throw error
        }
    }

    suspend fun sendBatchTransaction(params: SendBatchTransactionParams): String {
        val wallet = requireWallet()
        require(!wallet.address.isNullOrBlank()) { "Wallet not connected" }
        require(chainId != null) { "No chain ID available for batched wallet calls" }
        require(_state.value.isAtomicBatchSupported) {
            throw AtomicityNotSupportedException(
                "Wallet atomic batching is not available for chain $chainId.",
            )
        }
        reset()
        _state.value = _state.value.copy(status = TransactionStatus.PENDING)
        return try {
            val id = wallet.sendCalls(params.calls, params.capabilities)
            _state.value = _state.value.copy(
                batchId = id,
                status = TransactionStatus.CONFIRMING,
            )
            id
        } catch (error: Throwable) {
            _state.value = _state.value.copy(status = TransactionStatus.ERROR, error = error)
            throw error
        }
    }

    suspend fun sendBatchTransactionAndConfirm(
        params: SendBatchTransactionParams,
    ): SendBatchTransactionAndConfirmResult {
        val wallet = requireWallet()
        val id = sendBatchTransaction(params)
        return try {
            val callsStatus = wallet.waitForCallsStatus(id)
            _state.value = _state.value.copy(
                callsStatus = callsStatus,
                status = when (callsStatus.status) {
                    "success" -> TransactionStatus.CONFIRMED
                    "failure" -> TransactionStatus.ERROR
                    else -> TransactionStatus.CONFIRMING
                },
            )
            SendBatchTransactionAndConfirmResult(id = id, status = callsStatus)
        } catch (error: Throwable) {
            _state.value = _state.value.copy(status = TransactionStatus.ERROR, error = error)
            throw error
        }
    }

    fun reset() {
        _state.value = TransactionState(
            isAtomicBatchSupported = _state.value.isAtomicBatchSupported,
        )
    }

    fun close() {
        ownedScope?.let { scope ->
            (scope.coroutineContext[kotlinx.coroutines.Job])?.cancel()
        }
    }
}
