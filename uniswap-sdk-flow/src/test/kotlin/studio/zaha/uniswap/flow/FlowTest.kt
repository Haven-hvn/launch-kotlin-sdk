package studio.zaha.uniswap.flow

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.BlockTag
import studio.zaha.uniswap.eth.EthRpc
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.permit2.Eip712Domain
import studio.zaha.uniswap.permit2.TypedDataField
import studio.zaha.uniswap.sdk.UniswapSdkOptions
import studio.zaha.uniswap.sdk.V4Contracts
import studio.zaha.uniswap.sdk.WalletBatchCall
import studio.zaha.uniswap.swap.SwapRouteHop
import studio.zaha.uniswap.v4.PoolKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.math.BigInteger

private class FakeWallet(
    override val address: String = "0x1111111111111111111111111111111111111111",
) : Wallet {
    val sentTransactions = mutableListOf<Triple<String, String, BigInteger>>()
    var signedDomain: Eip712Domain? = null

    override suspend fun signTypedData(
        domain: Eip712Domain,
        types: Map<String, List<TypedDataField>>,
        message: Map<String, Any?>,
    ): String {
        signedDomain = domain
        return "0x" + "22".repeat(65)
    }

    override suspend fun sendTransaction(to: String, data: String, value: BigInteger): String {
        sentTransactions.add(Triple(to, data, value))
        return "0x" + "ab".repeat(32)
    }

    override suspend fun waitForTransactionReceipt(hash: String, confirmations: Int) =
        TxReceipt(hash = hash, status = true)

    override suspend fun getCapabilities(chainId: Int?): Map<String, Any?>? = mapOf(
        "atomic" to mapOf("status" to "supported"),
    )

    override suspend fun sendCalls(calls: List<WalletBatchCall>, capabilities: Map<String, Any?>?): String =
        "batch-1"

    override suspend fun waitForCallsStatus(id: String) = CallsStatus(status = "success")
}

private class FakeRpc : EthRpc {
    var blockTimestampValue: BigInteger = BigInteger.valueOf(1_700_000_000)

    private fun selector(data: String) = "0x" + data.substring(2, 10)

    override fun ethCall(to: String, data: String, blockTag: BlockTag): String {
        return when (selector(data)) {
            Abi.selectorHex("quoteExactInput((address,(address,uint24,int24,address,bytes)[],uint128))"),
            Abi.selectorHex("quoteExactOutput((address,(address,uint24,int24,address,bytes)[],uint128))"),
            -> Hex.bytesToHex(
                Abi.encode(
                    listOf(AbiType.UintT(256), AbiType.UintT(256)),
                    listOf(BigInteger.valueOf(995_000), BigInteger.valueOf(100)),
                ),
            )
            Abi.selectorHex("balanceOf(address)") ->
                Hex.bytesToHex(Abi.encode(listOf(AbiType.UintT(256)), listOf(BigInteger.valueOf(10_000_000))))
            Abi.selectorHex("allowance(address,address)") ->
                Hex.bytesToHex(Abi.encode(listOf(AbiType.UintT(256)), listOf(BigInteger.ONE.shiftLeft(200))))
            else -> "0x"
        }
    }

    override fun getBalance(address: String, blockTag: BlockTag): BigInteger =
        BigInteger.valueOf(10_000_000_000)

    override fun getBlockTimestamp(blockTag: BlockTag): BigInteger = blockTimestampValue

    override fun chainId(): Long = 1L

    override fun multicall(calls: List<EthRpc.RpcCall>, blockTag: BlockTag): List<String> =
        calls.map { call ->
            when (selector(call.data)) {
                Abi.selectorHex("symbol()") ->
                    Hex.bytesToHex(Abi.encode(listOf(AbiType.StringT), listOf(if (call.to.endsWith("0001")) "TK0" else "TK1")))
                Abi.selectorHex("name()") ->
                    Hex.bytesToHex(Abi.encode(listOf(AbiType.StringT), listOf("Token")))
                Abi.selectorHex("decimals()") ->
                    Hex.bytesToHex(Abi.encode(listOf(AbiType.UintT(8)), listOf(BigInteger.valueOf(18))))
                Abi.selectorHex("getSlot0(bytes32)") ->
                    Hex.bytesToHex(
                        Abi.encode(
                            listOf(AbiType.UintT(160), AbiType.IntT(24), AbiType.UintT(24), AbiType.UintT(24)),
                            listOf(
                                BigInteger("79228162514264337593543950336"),
                                BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO,
                            ),
                        ),
                    )
                Abi.selectorHex("getLiquidity(bytes32)") ->
                    Hex.bytesToHex(Abi.encode(listOf(AbiType.UintT(128)), listOf(BigInteger.valueOf(1000))))
                Abi.selectorHex("allowance(address,address,address)") ->
                    Hex.bytesToHex(
                        Abi.encode(
                            listOf(AbiType.TupleT(listOf(AbiType.UintT(160), AbiType.UintT(48), AbiType.UintT(48)))),
                            listOf(listOf(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO)),
                        ),
                    )
                else -> ethCall(call.to, call.data, blockTag)
            }
        }
}

class FlowTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val contracts = V4Contracts(
        poolManager = "0x0000000000000000000000000000000000000001",
        positionManager = "0x0000000000000000000000000000000000000002",
        quoter = "0x0000000000000000000000000000000000000009",
        stateView = "0x0000000000000000000000000000000000000003",
        universalRouter = "0x0000000000000000000000000000000000000005",
        permit2 = "0x0000000000000000000000000000000000000006",
        weth = "0x0000000000000000000000000000000000000004",
    )

    private fun provider(): UniswapSdkProvider = UniswapSdkProvider(
        config = UniswapSdkConfig(contracts = mapOf(1 to contracts)),
        rpcForChain = { FakeRpc() },
    )

    @Test
    fun formatUnitsCases() {
        assertEquals("1.5", formatUnits(BigInteger.valueOf(1_500_000), 6))
        assertEquals("1", formatUnits(BigInteger.valueOf(1_000_000), 6))
        assertEquals("0.000001", formatUnits(BigInteger.ONE, 6))
        assertEquals("0", formatUnits(BigInteger.ZERO, 6))
    }

    @Test
    fun tokenControllerNative() {
        val wallet = FakeWallet()
        val controller = TokenController(
            provider = provider(),
            chainId = 1,
            wallet = wallet,
            tokenAddress = Hex.ZERO_ADDRESS,
            scope = scope,
        )
        val data = controller.state.value.dataOrNull
        assertNotNull(data)
        assertEquals("ETH", data!!.token.symbol)
        assertEquals(18, data.token.decimals)
        assertNotNull(data.balance)
        assertEquals(BigInteger.valueOf(10_000_000_000), data.balance!!.raw)
    }

    @Test
    fun swapControllerQuoteAndExecuteAll() = runBlocking {
        val wallet = FakeWallet()
        val token0 = "0x0000000000000000000000000000000000000001"
        val token1 = "0x0000000000000000000000000000000000000002"
        val poolKey = PoolKey(token0, token1, 3000, 60, Hex.ZERO_ADDRESS)
        val controller = SwapController(
            provider = provider(),
            chainId = 1,
            wallet = wallet,
            params = UseSwapParams.ExactInput(
                route = listOf(SwapRouteHop(poolKey)),
                currency = token1,
                amount = BigInteger.valueOf(1000),
            ),
            scope = scope,
        )

        val quote = controller.quoteQuery.state.value.dataOrNull as QuoteData.ExactInputQuoteData
        assertEquals(BigInteger.valueOf(995_000), quote.amountOut)
        assertEquals(BigInteger.valueOf(990_025), quote.minAmountOut) // 0.5% slippage

        val hash = controller.executeAll()
        assertEquals("0x" + "ab".repeat(32), hash)
        assertEquals(1, wallet.sentTransactions.size)
        val sent = wallet.sentTransactions[0]
        assertEquals(contracts.universalRouter, sent.first)
        assertTrue(sent.second.startsWith(Abi.selectorHex("execute(bytes,bytes[],uint256)")))
        assertNotNull(wallet.signedDomain)
        assertEquals("Permit2", wallet.signedDomain!!.name)
    }
}
