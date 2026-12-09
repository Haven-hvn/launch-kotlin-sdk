package studio.zaha.uniswap.eth

import java.math.BigInteger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Block selector for reads (port of the viem `blockNumber`/`blockTag` options). */
sealed interface BlockTag {
    data object Latest : BlockTag
    data object Pending : BlockTag
    data object Safe : BlockTag
    data object Finalized : BlockTag
    data class Number(val blockNumber: BigInteger) : BlockTag

    fun toJsonParam(): Any = when (this) {
        Latest -> "latest"
        Pending -> "pending"
        Safe -> "safe"
        Finalized -> "finalized"
        is Number -> Hex.quantity(blockNumber)
    }
}

class RpcRevertedException(
    message: String,
    val revertData: String? = null,
) : RuntimeException(message)

class RpcException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Minimal JSON-RPC surface the SDK needs (port of the subset of viem's
 * PublicClient used by the TS SDK: readContract, multicall, simulateContract,
 * getBlock, getBalance).
 */
interface EthRpc {
    /** eth_call. Returns 0x-prefixed hex return data. Throws [RpcRevertedException] on revert. */
    fun ethCall(to: String, data: String, blockTag: BlockTag = BlockTag.Latest): String

    /** eth_getBalance for [address] (native balance, wei). */
    fun getBalance(address: String, blockTag: BlockTag = BlockTag.Latest): BigInteger

    /** Block timestamp (seconds) for the given block. */
    fun getBlockTimestamp(blockTag: BlockTag = BlockTag.Latest): BigInteger

    /** eth_chainId. */
    fun chainId(): Long

    /**
     * Multicall via Multicall3, with `allowFailure = false` semantics:
     * returns the raw return-data hex of every call, or throws if any call reverts.
     */
    fun multicall(calls: List<RpcCall>, blockTag: BlockTag = BlockTag.Latest): List<String>

    data class RpcCall(val to: String, val data: String)
}

/** Default [EthRpc] implementation backed by Multicall3 `aggregate3`. */
object Multicall3 {
    const val ADDRESS = "0xcA11bde05977b3631167028862bE2a173976CA11"

    private val AGGREGATE3_TYPES = listOf(
        AbiType.arrayOf(
            AbiType.TupleT(listOf(
                AbiType.AddressT, AbiType.BoolT, AbiType.BytesT,
            )),
        ),
    )

    data class Call(val target: String, val allowFailure: Boolean, val callData: ByteArray)

    fun encodeAggregate3(calls: List<Call>): String {
        val values = listOf(calls.map { listOf(it.target, it.allowFailure, it.callData) })
        return Abi.encodeCall("aggregate3((address,bool,bytes)[])", AGGREGATE3_TYPES, values)
    }

    fun decodeAggregate3(hexData: String): List<BooleanArrayResult> {
        val types = listOf(
            AbiType.arrayOf(AbiType.TupleT(listOf(AbiType.BoolT, AbiType.BytesT))),
        )
        val decoded = Abi.decode(types, Hex.hexToBytes(hexData))
        val results = decoded[0] as List<*>
        return results.map { item ->
            val tuple = item as List<*>
            BooleanArrayResult(tuple[0] as Boolean, tuple[1] as ByteArray)
        }
    }

    data class BooleanArrayResult(val success: Boolean, val returnData: ByteArray)
}

/** [EthRpc.multicall] default implementation shared by all transports. */
fun EthRpc.multicallOrThrow(calls: List<EthRpc.RpcCall>, blockTag: BlockTag): List<String> {
    if (calls.isEmpty()) return emptyList()
    val data = Multicall3.encodeAggregate3(
        calls.map { Multicall3.Call(it.to, true, Hex.hexToBytes(it.data)) },
    )
    val raw = ethCall(Multicall3.ADDRESS, data, blockTag)
    val results = Multicall3.decodeAggregate3(raw)
    return results.mapIndexed { index, result ->
        if (!result.success) {
            val revertHex = Hex.bytesToHex(result.returnData)
            throw RpcRevertedException(
                "Multicall3 call ${index + 1} to ${calls[index].to} failed: $revertHex",
                revertHex,
            )
        }
        Hex.bytesToHex(result.returnData)
    }
}

/**
 * JSON-RPC over HTTP using the JDK HttpClient. Pass [pinnedBlock] to pin every
 * read to a fixed block (mirrors the TS integration tests' pinned client).
 */
class HttpEthRpc(
    private val url: String,
    private val pinnedBlock: BigInteger? = null,
    private val timeout: Duration = Duration.ofSeconds(30),
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build(),
) : EthRpc {
    private var requestId = 0L

    private fun effective(tag: BlockTag): BlockTag =
        if (pinnedBlock != null && tag == BlockTag.Latest) BlockTag.Number(pinnedBlock) else tag

    override fun ethCall(to: String, data: String, blockTag: BlockTag): String {
        val result = rpc(
            "eth_call",
            listOf(mapOf("to" to to, "data" to data), effective(blockTag).toJsonParam()),
        )
        return result as? String ?: throw RpcException("eth_call returned non-string result: $result")
    }

    override fun getBalance(address: String, blockTag: BlockTag): BigInteger {
        val result = rpc("eth_getBalance", listOf(address, effective(blockTag).toJsonParam()))
        return Hex.parseQuantity(result as String)
    }

    override fun getBlockTimestamp(blockTag: BlockTag): BigInteger {
        val result = rpc("eth_getBlockByNumber", listOf(effective(blockTag).toJsonParam(), false))
        val block = result as? Map<*, *> ?: throw RpcException("eth_getBlockByNumber returned: $result")
        val timestamp = block["timestamp"] as? String
            ?: throw RpcException("Block response missing timestamp: $result")
        return Hex.parseQuantity(timestamp)
    }

    override fun chainId(): Long {
        val result = rpc("eth_chainId", emptyList<Any?>())
        return Hex.parseQuantity(result as String).toLong()
    }

    override fun multicall(calls: List<EthRpc.RpcCall>, blockTag: BlockTag): List<String> {
        if (calls.isEmpty()) return emptyList()
        val data = Multicall3.encodeAggregate3(
            calls.map { Multicall3.Call(it.to, true, Hex.hexToBytes(it.data)) },
        )
        val raw = ethCall(Multicall3.ADDRESS, data, blockTag)
        val results = Multicall3.decodeAggregate3(raw)
        return results.mapIndexed { index, result ->
            if (!result.success) {
                val revertHex = Hex.bytesToHex(result.returnData)
                throw RpcRevertedException(
                    "Multicall3 call ${index + 1} to ${calls[index].to} failed: $revertHex",
                    revertHex,
                )
            }
            Hex.bytesToHex(result.returnData)
        }
    }

    private fun rpc(method: String, params: List<Any?>): Any? {
        val id = synchronized(this) { ++requestId }
        val payload = MiniJson.stringify(
            linkedMapOf<String, Any?>(
                "jsonrpc" to "2.0",
                "id" to id,
                "method" to method,
                "params" to params,
            ),
        )
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: Exception) {
            throw RpcException("JSON-RPC $method to $url failed: ${e.message}", e)
        }
        if (response.statusCode() !in 200..299) {
            throw RpcException("JSON-RPC $method HTTP ${response.statusCode()}: ${response.body()}")
        }
        val parsed = MiniJson.parse(response.body()) as? Map<*, *>
            ?: throw RpcException("JSON-RPC $method returned non-object: ${response.body()}")
        val error = parsed["error"] as? Map<*, *>
        if (error != null) {
            val message = error["message"]?.toString() ?: "RPC error"
            val data = error["data"]?.toString()
            // Execution reverts surface here; decode the revert reason when present.
            throw RpcRevertedException("JSON-RPC $method reverted: $message", data)
        }
        return parsed["result"]
    }
}
