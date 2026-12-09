package studio.zaha.uniswap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.HttpEthRpc
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.sdk.BuildAddLiquidityArgs
import studio.zaha.uniswap.sdk.BuildCollectFeesArgs
import studio.zaha.uniswap.sdk.BuildRemoveLiquidityArgs
import studio.zaha.uniswap.sdk.BuildSwapCallDataArgs
import studio.zaha.uniswap.sdk.PreparePermit2BatchDataArgs
import studio.zaha.uniswap.sdk.SwapQuoteParams
import studio.zaha.uniswap.sdk.UniswapSdk
import studio.zaha.uniswap.sdk.getPoolKeyFromPoolId
import studio.zaha.uniswap.swap.SwapRouteHop
import studio.zaha.uniswap.swap.SwapRoutePoolHop
import studio.zaha.uniswap.v4.Pool
import studio.zaha.uniswap.v4.PoolKey
import java.math.BigInteger

/**
 * Live Unichain RPC integration tests pinned at block 39629268, mirroring
 * the TS integration tests.
 */
@Tag("integration")
class IntegrationTest {
    private val rpc = HttpEthRpc("https://mainnet.unichain.org", BigInteger.valueOf(39_629_268))
    private val sdk = UniswapSdk.create(rpc, 130)

    private val eth = Hex.ZERO_ADDRESS
    private val weth = "0x4200000000000000000000000000000000000006"
    private val usdc = "0x078d782b760474a361dda0af3839290b0ef57ad6"
    private val recipient = "0x2222222222222222222222222222222222222222"
    private val owner = "0x1111111111111111111111111111111111111111"

    private val poolKey = PoolKey(eth, usdc, 500, 10, Hex.ZERO_ADDRESS)
    private val wethPoolKey = PoolKey(weth, usdc, 3000, 60, Hex.ZERO_ADDRESS)

    private fun decodeExecute(calldata: String): Triple<String, List<String>, BigInteger> {
        val decoded = Abi.decode(
            listOf(AbiType.BytesT, AbiType.ArrayT(AbiType.BytesT), AbiType.UintT(256)),
            Hex.hexToBytes("0x" + calldata.substring(10)),
        )
        @Suppress("UNCHECKED_CAST")
        val inputs = (decoded[1] as List<ByteArray>).map { Hex.bytesToHex(it) }
        return Triple(Hex.bytesToHex(decoded[0] as ByteArray), inputs, decoded[2] as BigInteger)
    }

    @Test
    fun getPool() {
        val pool = sdk.getPool(poolKey)
        assertEquals(500, pool.fee)
        assertEquals(10, pool.tickSpacing)
        assertEquals(BigInteger("85574567509471904"), pool.liquidity)
        assertEquals(BigInteger("3478956592539674946755639"), pool.sqrtRatioX96)
        assertEquals(-200678, pool.tickCurrent)
    }

    @Test
    fun getTokens() {
        val (currencyA, currencyB) = sdk.getTokens(listOf(eth, usdc))
        assertEquals("ETH", currencyA.symbol)
        assertEquals(18, currencyA.decimals)
        assertEquals("Ether", currencyA.name)
        assertEquals("USDC", currencyB.symbol)
        assertEquals("USDC", currencyB.name)
        assertEquals(6, currencyB.decimals)
    }

    @Test
    fun getPoolKeyFromPoolId() {
        val tokens = sdk.getTokens(listOf(poolKey.currency0, poolKey.currency1))
        val poolId = Pool.getPoolId(tokens[0], tokens[1], 500, 10, Hex.ZERO_ADDRESS)
        assertEquals("0x3258f413c7a88cda2fa8709a589d221a80f6574f63df5a5b6774485d8acc39d9", poolId.lowercase())
        val fetched = getPoolKeyFromPoolId(poolId, sdk.instance)
        assertEquals(poolKey.currency0.lowercase(), fetched.currency0.lowercase())
        assertEquals(poolKey.currency1.lowercase(), fetched.currency1.lowercase())
        assertEquals(500, fetched.fee)
        assertEquals(10, fetched.tickSpacing)
        assertEquals(Hex.ZERO_ADDRESS, fetched.hooks)
    }

    @Test
    fun getTickInfo() {
        val zero = sdk.getTickInfo(poolKey, 0)
        assertEquals(BigInteger.ZERO, zero.liquidityGross)
        assertEquals(BigInteger.ZERO, zero.liquidityNet)
        assertEquals(BigInteger.ZERO, zero.feeGrowthOutside0X128)
        assertEquals(BigInteger.ZERO, zero.feeGrowthOutside1X128)

        val info = sdk.getTickInfo(poolKey, -200680)
        assertEquals(BigInteger("12245854061"), info.liquidityGross)
        assertEquals(BigInteger("-1256672073"), info.liquidityNet)
        assertEquals(BigInteger("60829862117643251366686230584285070809528"), info.feeGrowthOutside0X128)
        assertEquals(BigInteger("114951898697493385668425756243053"), info.feeGrowthOutside1X128)
    }

    @Test
    fun getQuoteExactInput() {
        val quote = sdk.getQuote(
            SwapQuoteParams.ExactInput(
                route = listOf(SwapRouteHop(poolKey)),
                currency = usdc,
                amount = BigInteger("1000000"),
            ),
        )
        assertEquals(BigInteger("518374739793346"), quote.amountOut)
        assertEquals(BigInteger("1000000"), quote.amountIn)
        assertEquals(usdc.lowercase(), quote.meta.resolvedCurrencyIn.lowercase())
        assertEquals(eth, quote.meta.resolvedCurrencyOut)
    }

    @Test
    fun getQuoteExactOutput() {
        val quote = sdk.getQuote(
            SwapQuoteParams.ExactOutput(
                route = listOf(SwapRouteHop(poolKey)),
                currency = eth,
                amount = BigInteger("518374739793346"),
            ),
        )
        assertEquals(BigInteger("1000000"), quote.amountIn)
        assertEquals(BigInteger("518374739793346"), quote.amountOut)
    }

    @Test
    fun buildSwapCallDataSingleHop() {
        val pool = sdk.getPool(poolKey)
        val expectedDeadline = rpc.getBlockTimestamp() + BigInteger.valueOf(600)
        val result = sdk.buildSwapCallData(
            BuildSwapCallDataArgs.ExactInput(
                route = listOf(SwapRoutePoolHop(pool)),
                recipient = recipient,
                currency = usdc,
                amount = BigInteger.valueOf(1_000_000),
                minAmountOut = BigInteger.ZERO,
            ),
        )
        val (commands, _, deadline) = decodeExecute(result.calldata)
        assertEquals("0x10", commands)
        assertEquals(expectedDeadline, deadline)
        assertEquals("0", result.value)
    }

    @Test
    fun buildSwapCallDataMultiHopNative() {
        val pools = listOf(sdk.getPool(poolKey), sdk.getPool(wethPoolKey))
        val result = sdk.buildSwapCallData(
            BuildSwapCallDataArgs.ExactInput(
                route = pools.map { SwapRoutePoolHop(it) },
                recipient = recipient,
                currency = eth,
                amount = BigInteger.valueOf(1_000_000),
                minAmountOut = BigInteger.ZERO,
            ),
        )
        val (commands, inputs, deadline) = decodeExecute(result.calldata)
        assertEquals("0x10", commands)
        val v4 = Abi.decode(listOf(AbiType.BytesT, AbiType.ArrayT(AbiType.BytesT)), Hex.hexToBytes(inputs[0]))
        assertEquals("0x070b0e", Hex.bytesToHex(v4[0] as ByteArray))
        @Suppress("UNCHECKED_CAST")
        val params = v4[1] as List<ByteArray>
        val settle = Abi.decode(
            listOf(AbiType.AddressT, AbiType.UintT(256), AbiType.BoolT), params[1],
        )
        assertEquals(eth, settle[0])
        assertEquals(BigInteger.valueOf(1_000_000), settle[1])
        assertEquals(false, settle[2])
        assertTrue(deadline > BigInteger.ZERO)
        assertEquals("1000000", result.value)
    }

    @Test
    fun buildSwapCallDataWrapUnwrap() {
        val wethPool = sdk.getPool(wethPoolKey)
        val wrap = sdk.buildSwapCallData(
            BuildSwapCallDataArgs.ExactInput(
                route = listOf(SwapRoutePoolHop(wethPool)),
                recipient = recipient,
                currency = weth,
                amount = BigInteger.valueOf(1_000_000),
                minAmountOut = BigInteger.ZERO,
                useNativeToken = true,
            ),
        )
        assertEquals("0x0b10", decodeExecute(wrap.calldata).first)
        assertEquals("1000000", wrap.value)

        val unwrap = sdk.buildSwapCallData(
            BuildSwapCallDataArgs.ExactInput(
                route = listOf(SwapRoutePoolHop(wethPool)),
                recipient = recipient,
                currency = usdc,
                amount = BigInteger.valueOf(1_000_000),
                minAmountOut = BigInteger.ZERO,
                useNativeToken = true,
            ),
        )
        assertEquals("0x100c", decodeExecute(unwrap.calldata).first)
        assertEquals("0", unwrap.value)
    }

    @Test
    fun buildAddLiquidityCallDataGolden() {
        val pool = sdk.getPool(poolKey)
        val result = sdk.buildAddLiquidityCallData(
            BuildAddLiquidityArgs(
                pool = pool,
                amount0 = BigInteger("100000000000000"),
                recipient = recipient,
                slippageTolerance = 100,
            ),
        )
        assertEquals(ADD_LIQUIDITY_SNAPSHOT, result.calldata.lowercase())
        assertEquals("0x5b685c31f8be", result.value)
    }

    @Test
    fun buildRemoveLiquidityCallDataGolden() {
        val result = sdk.buildRemoveLiquidityCallData(
            BuildRemoveLiquidityArgs(
                tokenId = "2464331",
                liquidityPercentage = 100,
                slippageTolerance = 100,
            ),
        )
        assertEquals(REMOVE_LIQUIDITY_SNAPSHOT, result.calldata.lowercase())
        assertEquals("0x00", result.value)
    }

    @Test
    fun buildCollectFeesCallDataGolden() {
        val result = sdk.buildCollectFeesCallData(
            BuildCollectFeesArgs(tokenId = "2464331", recipient = recipient),
        )
        assertEquals(COLLECT_FEES_SNAPSHOT, result.calldata.lowercase())
        assertEquals("0x00", result.value)
    }

    @Test
    fun preparePermit2BatchData() {
        val expectedDeadline = rpc.getBlockTimestamp() + BigInteger.valueOf(600)
        val prepared = sdk.preparePermit2BatchData(
            PreparePermit2BatchDataArgs(
                tokens = listOf(eth, usdc),
                owner = owner,
                spender = sdk.getContractAddress("universalRouter"),
            ),
        )
        assertEquals("PermitBatch", prepared.toSign.primaryType)
        assertEquals(130, prepared.toSign.domain.chainId)
        assertEquals(1, prepared.permitBatch.details.size)
        val detail = prepared.permitBatch.details[0]
        assertEquals(usdc.lowercase(), detail.token.lowercase())
        assertEquals(studio.zaha.uniswap.core.MaxUint160, detail.amount)
        assertEquals(expectedDeadline, detail.expiration)
        assertEquals(BigInteger.ZERO, detail.nonce)
        val signature = "0x" + "11".repeat(65)
        val signed = prepared.buildPermit2BatchDataWithSignature(signature)
        assertEquals(owner.lowercase(), signed.owner.lowercase())
        assertEquals(signature, signed.signature)
    }

    companion object {
        private const val ADD_LIQUIDITY_SNAPSHOT = "0xdd46508f0000000000000000000000000000000000000000000000000000000000000040000000000000000000000000000000000000000000000000000000006985d3f30000000000000000000000000000000000000000000000000000000000000380000000000000000000000000000000000000000000000000000000000000004000000000000000000000000000000000000000000000000000000000000000800000000000000000000000000000000000000000000000000000000000000003020d140000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000300000000000000000000000000000000000000000000000000000000000000600000000000000000000000000000000000000000000000000000000000000220000000000000000000000000000000000000000000000000000000000000028000000000000000000000000000000000000000000000000000000000000001a00000000000000000000000000000000000000000000000000000000000000000000000000000000000000000078d782b760474a361dda0af3839290b0ef57ad600000000000000000000000000000000000000000000000000000000000001f4000000000000000000000000000000000000000000000000000000000000000a0000000000000000000000000000000000000000000000000000000000000000fffffffffffffffffffffffffffffffffffffffffffffffffffffffffff2761a00000000000000000000000000000000000000000000000000000000000d89e60000000000000000000000000000000000000000000000000000000105ba444a00000000000000000000000000000000000000000000000000005b685c31f8be000000000000000000000000000000000000000000000000000000000002f4f000000000000000000000000022222222222222222222222222222222222222220000000000000000000000000000000000000000000000000000000000000180000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000400000000000000000000000000000000000000000000000000000000000000000000000000000000000000000078d782b760474a361dda0af3839290b0ef57ad6000000000000000000000000000000000000000000000000000000000000004000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000001"
        private const val REMOVE_LIQUIDITY_SNAPSHOT = "0xdd46508f0000000000000000000000000000000000000000000000000000000000000040000000000000000000000000000000000000000000000000000000006985d3f30000000000000000000000000000000000000000000000000000000000000240000000000000000000000000000000000000000000000000000000000000004000000000000000000000000000000000000000000000000000000000000000800000000000000000000000000000000000000000000000000000000000000002011100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000020000000000000000000000000000000000000000000000000000000000000040000000000000000000000000000000000000000000000000000000000000012000000000000000000000000000000000000000000000000000000000000000c00000000000000000000000000000000000000000000000000000000000259a4b000000000000000000000000000000000000000000000000000000009af9a13f0000000000000000000000000000000000000000000000000000000000ad8c3d000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000a0000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000600000000000000000000000000555e30da8f98308edb960aa94c0db47230d2b9c000000000000000000000000078d782b760474a361dda0af3839290b0ef57ad60000000000000000000000000000000000000000000000000000000000000001"
        private const val COLLECT_FEES_SNAPSHOT = "0xdd46508f0000000000000000000000000000000000000000000000000000000000000040000000000000000000000000000000000000000000000000000000006985d3f30000000000000000000000000000000000000000000000000000000000000240000000000000000000000000000000000000000000000000000000000000004000000000000000000000000000000000000000000000000000000000000000800000000000000000000000000000000000000000000000000000000000000002011100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000020000000000000000000000000000000000000000000000000000000000000040000000000000000000000000000000000000000000000000000000000000012000000000000000000000000000000000000000000000000000000000000000c00000000000000000000000000000000000000000000000000000000000259a4b00000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000a0000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000600000000000000000000000000555e30da8f98308edb960aa94c0db47230d2b9c000000000000000000000000078d782b760474a361dda0af3839290b0ef57ad60000000000000000000000002222222222222222222222222222222222222222"
    }
}
