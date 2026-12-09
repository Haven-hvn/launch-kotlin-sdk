package studio.zaha.uniswap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.zaha.uniswap.core.Ether
import studio.zaha.uniswap.core.Token
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.BlockTag
import studio.zaha.uniswap.eth.EthRpc
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.eth.bytesAt
import studio.zaha.uniswap.eth.listAt
import studio.zaha.uniswap.sdk.BuildAddLiquidityArgs
import studio.zaha.uniswap.sdk.BuildSwapCallDataArgs
import studio.zaha.uniswap.sdk.SwapQuoteParams
import studio.zaha.uniswap.sdk.UniswapSdk
import studio.zaha.uniswap.sdk.V4Contracts
import studio.zaha.uniswap.sdk.getDefaultDeadline
import studio.zaha.uniswap.swap.SwapRouteHop
import studio.zaha.uniswap.swap.SwapRoutePoolHop
import studio.zaha.uniswap.v4.Pool
import studio.zaha.uniswap.v4.PoolKey
import java.math.BigInteger

private fun fakeInstance(rpc: FakeEthRpc, chainId: Int = 1): UniswapSdk {
    val contracts = V4Contracts(
        poolManager = "0x0000000000000000000000000000000000000001",
        positionManager = "0x0000000000000000000000000000000000000002",
        quoter = "0x0000000000000000000000000000000000000009",
        stateView = "0x0000000000000000000000000000000000000003",
        universalRouter = "0x0000000000000000000000000000000000000005",
        permit2 = "0x0000000000000000000000000000000000000006",
        weth = "0x0000000000000000000000000000000000000004",
    )
    return UniswapSdk.create(
        rpc, chainId,
        studio.zaha.uniswap.sdk.UniswapSdkOptions(contracts = contracts),
    )
}

class SdkOperationsTest {
    @Test
    fun `getDefaultDeadline offsets`() {
        val rpc = FakeEthRpc(blockTimestampValue = BigInteger.valueOf(1000))
        val sdk = fakeInstance(rpc)
        assertEquals(BigInteger.valueOf(1060), getDefaultDeadline(sdk.instance, 60))
        assertEquals(BigInteger.valueOf(1600), getDefaultDeadline(sdk.instance))
        assertThrows(IllegalArgumentException::class.java) { getDefaultDeadline(sdk.instance, 0) }
            .also { assertTrue(it.message!!.startsWith("Invalid deadlineDuration")) }
        assertThrows(IllegalArgumentException::class.java) { getDefaultDeadline(sdk.instance, -1) }
    }

    private val routeHop1 = SwapRouteHop(
        PoolKey(
            "0x0000000000000000000000000000000000000001",
            "0x0000000000000000000000000000000000000002",
            500, 10, Hex.ZERO_ADDRESS,
        ),
    )
    private val routeHop2 = SwapRouteHop(
        PoolKey(
            "0x0000000000000000000000000000000000000002",
            "0x0000000000000000000000000000000000000003",
            3000, 60, Hex.ZERO_ADDRESS,
        ),
    )

    @Test
    fun `getQuote exact-input multi-hop`() {
        var capturedTo: String? = null
        var capturedData: String? = null
        val rpc = FakeEthRpc(ethCallHandler = { to, data, _ ->
            capturedTo = to
            capturedData = data
            Hex.bytesToHex(
                Abi.encode(
                    listOf(AbiType.UintT(256), AbiType.UintT(256)),
                    listOf(BigInteger.valueOf(12345), BigInteger.valueOf(987)),
                ),
            )
        })
        val sdk = fakeInstance(rpc)
        val quote = sdk.getQuote(
            SwapQuoteParams.ExactInput(
                route = listOf(routeHop1, routeHop2),
                currency = "0x0000000000000000000000000000000000000001",
                amount = BigInteger.valueOf(1000),
            ),
        )
        assertEquals(BigInteger.valueOf(1000), quote.amountIn)
        assertEquals(BigInteger.valueOf(12345), quote.amountOut)
        assertEquals("0x0000000000000000000000000000000000000001", quote.meta.resolvedCurrencyIn.lowercase())
        assertEquals("0x0000000000000000000000000000000000000003", quote.meta.resolvedCurrencyOut.lowercase())
        assertEquals(sdk.getContractAddress("quoter"), capturedTo)

        // Decode the quoter params and verify the path.
        val data = capturedData!!
        assertEquals(Abi.selectorHex("quoteExactInput((address,(address,uint24,int24,address,bytes)[],uint128))"),
            "0x" + data.substring(2, 10))
        val paramsType = AbiType.TupleT(
            listOf(
                AbiType.AddressT,
                AbiType.ArrayT(
                    AbiType.TupleT(
                        listOf(
                            AbiType.AddressT, AbiType.UintT(24), AbiType.IntT(24),
                            AbiType.AddressT, AbiType.BytesT,
                        ),
                    ),
                ),
                AbiType.UintT(128),
            ),
        )
        val decoded = Abi.decode(listOf(paramsType), Hex.hexToBytes("0x" + data.substring(10)))
        val params = decoded[0] as List<*>
        assertEquals(BigInteger.valueOf(1000), params[2])
        val path = params[1] as List<*>
        assertEquals(2, path.size)
        val hop0 = path[0] as List<*>
        assertEquals(BigInteger.valueOf(500), hop0[1])
        assertEquals(BigInteger.valueOf(10), hop0[2])
    }

    @Test
    fun `getQuote exact-output multi-hop`() {
        val rpc = FakeEthRpc(ethCallHandler = { _, _, _ ->
            Hex.bytesToHex(
                Abi.encode(
                    listOf(AbiType.UintT(256), AbiType.UintT(256)),
                    listOf(BigInteger.valueOf(2000), BigInteger.valueOf(987)),
                ),
            )
        })
        val sdk = fakeInstance(rpc)
        val quote = sdk.getQuote(
            SwapQuoteParams.ExactOutput(
                route = listOf(routeHop1, routeHop2),
                currency = "0x0000000000000000000000000000000000000003",
                amount = BigInteger.valueOf(12345),
            ),
        )
        assertEquals(BigInteger.valueOf(2000), quote.amountIn)
        assertEquals(BigInteger.valueOf(12345), quote.amountOut)
    }

    @Test
    fun `getQuote resolves native metadata with useNativeToken`() {
        val rpc = FakeEthRpc(ethCallHandler = { _, _, _ ->
            Hex.bytesToHex(
                Abi.encode(
                    listOf(AbiType.UintT(256), AbiType.UintT(256)),
                    listOf(BigInteger.valueOf(2000), BigInteger.valueOf(987)),
                ),
            )
        })
        val sdk = fakeInstance(rpc)
        val weth = "0x0000000000000000000000000000000000000004"
        val quote = sdk.getQuote(
            SwapQuoteParams.ExactOutput(
                route = listOf(
                    SwapRouteHop(
                        PoolKey("0x0000000000000000000000000000000000000001", weth, 3000, 60, Hex.ZERO_ADDRESS),
                    ),
                ),
                currency = weth,
                amount = BigInteger.valueOf(12345),
                useNativeToken = true,
            ),
        )
        assertEquals(Hex.ZERO_ADDRESS, quote.meta.resolvedCurrencyOut)
        assertEquals("0x0000000000000000000000000000000000000001", quote.meta.resolvedCurrencyIn.lowercase())
    }

    @Test
    fun `getPool returns pool with zero liquidity`() {
        val token0 = Token(1, "0x0000000000000000000000000000000000000001", 18, "TK0", "Token 0")
        val token1 = Token(1, "0x0000000000000000000000000000000000000002", 18, "TK1", "Token 1")
        val rpc = FakeEthRpc()
        rpc.multicallHandler = { calls ->
            calls.map { call ->
                when {
                    call.data.startsWith(Abi.selectorHex("symbol()")) ->
                        Hex.bytesToHex(Abi.encode(listOf(AbiType.StringT), listOf(if (call.to == token0.address) "TK0" else "TK1")))
                    call.data.startsWith(Abi.selectorHex("name()")) ->
                        Hex.bytesToHex(Abi.encode(listOf(AbiType.StringT), listOf(if (call.to == token0.address) "Token 0" else "Token 1")))
                    call.data.startsWith(Abi.selectorHex("decimals()")) ->
                        Hex.bytesToHex(Abi.encode(listOf(AbiType.UintT(8)), listOf(BigInteger.valueOf(18))))
                    call.data.startsWith(Abi.selectorHex("getSlot0(bytes32)")) ->
                        Hex.bytesToHex(
                            Abi.encode(
                                listOf(AbiType.UintT(160), AbiType.IntT(24), AbiType.UintT(24), AbiType.UintT(24)),
                                listOf(BigInteger("79228162514264337593543950336"), BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO),
                            ),
                        )
                    call.data.startsWith(Abi.selectorHex("getLiquidity(bytes32)")) ->
                        Hex.bytesToHex(Abi.encode(listOf(AbiType.UintT(128)), listOf(BigInteger.ZERO)))
                    else -> "0x"
                }
            }
        }
        val sdk = fakeInstance(rpc)
        val pool = sdk.getPool(
            PoolKey(token0.address, token1.address, 3000, 60, Hex.ZERO_ADDRESS),
        )
        assertEquals(BigInteger.ZERO, pool.liquidity)
        assertEquals(BigInteger("79228162514264337593543950336"), pool.sqrtRatioX96)
    }

    // ---- buildSwapCallData ----

    private fun decodeExecute(calldata: String): Triple<ByteArray, List<ByteArray>, BigInteger> {
        assertTrue(calldata.startsWith(Abi.selectorHex("execute(bytes,bytes[],uint256)")))
        val decoded = Abi.decode(
            listOf(AbiType.BytesT, AbiType.ArrayT(AbiType.BytesT), AbiType.UintT(256)),
            Hex.hexToBytes("0x" + calldata.substring(10)),
        )
        return Triple(decoded.bytesAt(0), decoded.listAt(1).map { it as ByteArray }, decoded[2] as BigInteger)
    }

    private fun decodeV4Params(input: ByteArray): Pair<ByteArray, List<ByteArray>> {
        val decoded = Abi.decode(
            listOf(AbiType.BytesT, AbiType.ArrayT(AbiType.BytesT)), input,
        )
        @Suppress("UNCHECKED_CAST")
        return decoded[0] as ByteArray to (decoded[1] as List<ByteArray>)
    }

    private fun makePool(
        currencyA: studio.zaha.uniswap.core.Currency,
        currencyB: studio.zaha.uniswap.core.Currency,
        fee: Int = 3000,
        spacing: Int = 60,
    ): Pool = Pool(
        currencyA, currencyB, fee, spacing, Hex.ZERO_ADDRESS,
        BigInteger("79228162514264337593543950336"), BigInteger.ONE, 0,
    )

    @Test
    fun `buildSwapCallData single-hop erc20 exact-input`() {
        val rpc = FakeEthRpc(blockTimestampValue = BigInteger.valueOf(1_770_377_627))
        val sdk = fakeInstance(rpc)
        val token0 = Token(1, "0x0000000000000000000000000000000000000001", 18, "TK0", "Token 0")
        val token1 = Token(1, "0x0000000000000000000000000000000000000002", 18, "TK1", "Token 1")
        val pool = makePool(token0, token1)
        val recipient = "0x2222222222222222222222222222222222222222"

        val result = sdk.buildSwapCallData(
            BuildSwapCallDataArgs.ExactInput(
                route = listOf(SwapRoutePoolHop(pool)),
                recipient = recipient,
                currency = token1.address,
                amount = BigInteger.valueOf(1_000_000),
                minAmountOut = BigInteger.ZERO,
            ),
        )
        val (commands, inputs, deadline) = decodeExecute(result.calldata)
        assertEquals("0x10", Hex.bytesToHex(commands))
        assertEquals(BigInteger.valueOf(1_770_377_627L + 600), deadline)
        assertEquals("0", result.value)
        val (actions, v4Params) = decodeV4Params(inputs[0])
        assertEquals(7, actions[0].toInt()) // SWAP_EXACT_IN
        assertEquals(11, actions[1].toInt()) // SETTLE
        assertEquals(14, actions[2].toInt()) // TAKE
        val settle = Abi.decode(
            listOf(AbiType.AddressT, AbiType.UintT(256), AbiType.BoolT), v4Params[1],
        )
        assertEquals(token1.address, settle[0])
        assertEquals(BigInteger.ZERO, settle[1])
        assertEquals(true, settle[2])
    }

    @Test
    fun `buildSwapCallData native exact-input sets value and settle`() {
        val rpc = FakeEthRpc(blockTimestampValue = BigInteger.valueOf(1000))
        val contracts = V4Contracts(
            poolManager = "0x0000000000000000000000000000000000000001",
            positionManager = "0x0000000000000000000000000000000000000002",
            quoter = "0x0000000000000000000000000000000000000003",
            stateView = "0x0000000000000000000000000000000000000004",
            universalRouter = "0x0000000000000000000000000000000000000005",
            permit2 = "0x0000000000000000000000000000000000000006",
            weth = "0xC02aaA39b223FE8D0A0e5C4F27eAD9083C756Cc2",
        )
        val sdk = UniswapSdk.create(rpc, 1, studio.zaha.uniswap.sdk.UniswapSdkOptions(contracts = contracts))
        val usdc = Token(1, "0x078d782b760474a361dda0af3839290b0ef57ad6", 6, "USDC", "USDC")
        val pool = makePool(Ether.onChain(1), usdc, fee = 500, spacing = 10)
        val recipient = "0x2222222222222222222222222222222222222222"

        val result = sdk.buildSwapCallData(
            BuildSwapCallDataArgs.ExactInput(
                route = listOf(SwapRoutePoolHop(pool)),
                recipient = recipient,
                currency = Hex.ZERO_ADDRESS,
                amount = BigInteger.valueOf(1_000_000),
                minAmountOut = BigInteger.ZERO,
            ),
        )
        val (commands, inputs, _) = decodeExecute(result.calldata)
        assertEquals("0x10", Hex.bytesToHex(commands))
        val (actions, v4Params) = decodeV4Params(inputs[0])
        assertEquals("0x070b0e", Hex.bytesToHex(actions))
        val settle = Abi.decode(
            listOf(AbiType.AddressT, AbiType.UintT(256), AbiType.BoolT), v4Params[1],
        )
        assertEquals(Hex.ZERO_ADDRESS, settle[0])
        assertEquals(BigInteger.valueOf(1_000_000), settle[1])
        assertEquals(false, settle[2])
        assertEquals("1000000", result.value)
    }

    @Test
    fun `buildSwapCallData native exact-output adds sweep`() {
        val rpc = FakeEthRpc(blockTimestampValue = BigInteger.valueOf(1000))
        val contracts = V4Contracts(
            poolManager = "0x0000000000000000000000000000000000000001",
            positionManager = "0x0000000000000000000000000000000000000002",
            quoter = "0x0000000000000000000000000000000000000003",
            stateView = "0x0000000000000000000000000000000000000004",
            universalRouter = "0x0000000000000000000000000000000000000005",
            permit2 = "0x0000000000000000000000000000000000000006",
            weth = "0xC02aaA39b223FE8D0A0e5C4F27eAD9083C756Cc2",
        )
        val sdk = UniswapSdk.create(rpc, 1, studio.zaha.uniswap.sdk.UniswapSdkOptions(contracts = contracts))
        val usdc = Token(1, "0x078d782b760474a361dda0af3839290b0ef57ad6", 6, "USDC", "USDC")
        val pool = makePool(Ether.onChain(1), usdc, fee = 500, spacing = 10)
        val recipient = "0x2222222222222222222222222222222222222222"
        val maxIn = BigInteger("10000000000000000")

        val result = sdk.buildSwapCallData(
            BuildSwapCallDataArgs.ExactOutput(
                route = listOf(SwapRoutePoolHop(pool)),
                recipient = recipient,
                currency = usdc.address,
                amount = BigInteger.valueOf(1_000_000),
                maxAmountIn = maxIn,
            ),
        )
        val (commands, inputs, _) = decodeExecute(result.calldata)
        assertEquals("0x1004", Hex.bytesToHex(commands))
        assertEquals(2, inputs.size)
        val (actions, v4Params) = decodeV4Params(inputs[0])
        assertEquals("0x090b0e", Hex.bytesToHex(actions))
        val settle = Abi.decode(
            listOf(AbiType.AddressT, AbiType.UintT(256), AbiType.BoolT), v4Params[1],
        )
        assertEquals(maxIn, settle[1])
        assertEquals(false, settle[2])
        assertEquals(maxIn.toString(), result.value)
        // SWEEP input: (zeroAddress, recipient, 0)
        val sweep = Abi.decode(
            listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(256)), inputs[1],
        )
        assertEquals(Hex.ZERO_ADDRESS, sweep[0])
    }

    @Test
    fun `buildAddLiquidityCallData golden snapshot`() {
        val rpc = FakeEthRpc(blockTimestampValue = BigInteger.valueOf(1_770_377_627))
        val contracts = V4Contracts(
            poolManager = "0x0000000000000000000000000000000000000001",
            positionManager = "0x4529a01c7a0410167c5740c487a8de60232617bf",
            quoter = "0x0000000000000000000000000000000000000003",
            stateView = "0x0000000000000000000000000000000000000004",
            universalRouter = "0x0000000000000000000000000000000000000005",
            permit2 = "0x0000000000000000000000000000000000000006",
            weth = "0x4200000000000000000000000000000000000006",
        )
        val sdk = UniswapSdk.create(rpc, 130, studio.zaha.uniswap.sdk.UniswapSdkOptions(contracts = contracts))
        val usdc = Token(130, "0x078d782b760474a361dda0af3839290b0ef57ad6", 6, "USDC", "USDC")
        val pool = Pool(
            Ether.onChain(130), usdc, 500, 10, Hex.ZERO_ADDRESS,
            BigInteger("3478956592539674946755639"),
            BigInteger("85574567509471904"),
            -200678,
        )
        val result = sdk.buildAddLiquidityCallData(
            BuildAddLiquidityArgs(
                pool = pool,
                amount0 = BigInteger("100000000000000"),
                recipient = "0x2222222222222222222222222222222222222222",
                slippageTolerance = 100,
            ),
        )
        val expectedCalldata = "0xdd46508f0000000000000000000000000000000000000000000000000000000000000040000000000000000000000000000000000000000000000000000000006985d3f30000000000000000000000000000000000000000000000000000000000000380000000000000000000000000000000000000000000000000000000000000004000000000000000000000000000000000000000000000000000000000000000800000000000000000000000000000000000000000000000000000000000000003020d140000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000300000000000000000000000000000000000000000000000000000000000000600000000000000000000000000000000000000000000000000000000000000220000000000000000000000000000000000000000000000000000000000000028000000000000000000000000000000000000000000000000000000000000001a00000000000000000000000000000000000000000000000000000000000000000000000000000000000000000078d782b760474a361dda0af3839290b0ef57ad600000000000000000000000000000000000000000000000000000000000001f4000000000000000000000000000000000000000000000000000000000000000a0000000000000000000000000000000000000000000000000000000000000000fffffffffffffffffffffffffffffffffffffffffffffffffffffffffff2761a00000000000000000000000000000000000000000000000000000000000d89e60000000000000000000000000000000000000000000000000000000105ba444a00000000000000000000000000000000000000000000000000005b685c31f8be000000000000000000000000000000000000000000000000000000000002f4f000000000000000000000000022222222222222222222222222222222222222220000000000000000000000000000000000000000000000000000000000000180000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000400000000000000000000000000000000000000000000000000000000000000000000000000000000000000000078d782b760474a361dda0af3839290b0ef57ad6000000000000000000000000000000000000000000000000000000000000004000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000001"
        assertEquals(expectedCalldata, result.calldata.lowercase())
        assertEquals("0x5b685c31f8be", result.value)
    }

    @Test
    fun `buildSwapCallData validation errors`() {
        val rpc = FakeEthRpc(blockTimestampValue = BigInteger.valueOf(1000))
        val sdk = fakeInstance(rpc)
        val token0 = Token(1, "0x0000000000000000000000000000000000000001", 18, "TK0", "Token 0")
        val token1 = Token(1, "0x0000000000000000000000000000000000000002", 18, "TK1", "Token 1")
        val pool = makePool(token0, token1)
        val recipient = "0x2222222222222222222222222222222222222222"

        assertThrows(IllegalArgumentException::class.java) {
            sdk.buildSwapCallData(
                BuildSwapCallDataArgs.ExactInput(
                    route = listOf(SwapRoutePoolHop(pool)),
                    recipient = recipient,
                    currency = token1.address,
                    amount = BigInteger.ZERO,
                    minAmountOut = BigInteger.ZERO,
                ),
            )
        }.also { assertTrue(it.message!!.startsWith("Invalid exactInput.amount")) }

        assertThrows(IllegalArgumentException::class.java) {
            sdk.buildSwapCallData(
                BuildSwapCallDataArgs.ExactInput(
                    route = listOf(SwapRoutePoolHop(pool)),
                    recipient = recipient,
                    currency = token1.address,
                    amount = BigInteger.ONE,
                    minAmountOut = BigInteger.valueOf(-1),
                ),
            )
        }.also { assertTrue(it.message!!.startsWith("Invalid minAmountOut")) }
    }
}
