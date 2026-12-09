package studio.zaha.uniswap.flow

import studio.zaha.uniswap.permit2.Eip712Domain
import studio.zaha.uniswap.permit2.TypedDataField
import studio.zaha.uniswap.sdk.WalletBatchCall
import java.math.BigInteger

/**
 * Wallet surface the TS hooks obtain from wagmi (useAccount, useSignTypedData,
 * useSendTransaction, useSendCalls, useWaitForTransactionReceipt,
 * useWaitForCallsStatus, useCapabilities). Implement this with your wallet
 * stack (injected providers, WalletConnect, in-app key, ...).
 */
interface Wallet {
    /** Connected account address, or null when no wallet is connected. */
    val address: String?

    /** Sign EIP-712 typed data; returns the 0x-prefixed signature. */
    suspend fun signTypedData(
        domain: Eip712Domain,
        types: Map<String, List<TypedDataField>>,
        message: Map<String, Any?>,
    ): String

    /** Broadcast a transaction; returns the tx hash. */
    suspend fun sendTransaction(to: String, data: String, value: BigInteger = BigInteger.ZERO): String

    /** Optional gas estimator; when null the controller skips the 2x estimate. */
    suspend fun estimateGas(to: String, data: String, value: BigInteger): BigInteger? = null

    /** Wait for [confirmations] block confirmations of [hash]. */
    suspend fun waitForTransactionReceipt(hash: String, confirmations: Int = 1): TxReceipt

    /** EIP-5792 wallet capabilities for [chainId], if the wallet supports asking. */
    suspend fun getCapabilities(chainId: Int?): Map<String, Any?>? = null

    /** Submit an atomic EIP-5792 `wallet_sendCalls` batch; returns the batch id. */
    suspend fun sendCalls(
        calls: List<WalletBatchCall>,
        capabilities: Map<String, Any?>? = null,
    ): String

    /** Wait for the final `wallet_getCallsStatus` of a batch. */
    suspend fun waitForCallsStatus(id: String): CallsStatus
}

data class TxReceipt(
    val hash: String,
    val status: Boolean,
    val blockNumber: BigInteger? = null,
)

data class CallsStatus(
    val status: String,
    val receipts: List<Map<String, Any?>> = emptyList(),
)

class AtomicityNotSupportedException(message: String) : RuntimeException(message)
