package studio.zaha.uniswap

import studio.zaha.uniswap.eth.BlockTag
import studio.zaha.uniswap.eth.EthRpc
import java.math.BigInteger

/** Configurable fake RPC for hermetic tests. */
class FakeEthRpc(
    var blockTimestampValue: BigInteger = BigInteger.ZERO,
    var ethCallHandler: (to: String, data: String, tag: BlockTag) -> String = { _, _, _ -> "0x" },
    var multicallHandler: ((List<EthRpc.RpcCall>) -> List<String>)? = null,
    var balanceValue: BigInteger = BigInteger.ZERO,
    var chainIdValue: Long = 1L,
) : EthRpc {
    val ethCalls = mutableListOf<Triple<String, String, BlockTag>>()
    val multicallRequests = mutableListOf<List<EthRpc.RpcCall>>()

    override fun ethCall(to: String, data: String, blockTag: BlockTag): String {
        ethCalls.add(Triple(to, data, blockTag))
        return ethCallHandler(to, data, blockTag)
    }

    override fun getBalance(address: String, blockTag: BlockTag): BigInteger = balanceValue

    override fun getBlockTimestamp(blockTag: BlockTag): BigInteger = blockTimestampValue

    override fun chainId(): Long = chainIdValue

    override fun multicall(calls: List<EthRpc.RpcCall>, blockTag: BlockTag): List<String> {
        multicallRequests.add(calls)
        multicallHandler?.let { return it(calls) }
        return calls.map { ethCall(it.to, it.data, blockTag) }
    }
}
