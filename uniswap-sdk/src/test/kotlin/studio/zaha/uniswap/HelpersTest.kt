package studio.zaha.uniswap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.zaha.uniswap.core.Ether
import studio.zaha.uniswap.core.Percent
import studio.zaha.uniswap.core.Token
import studio.zaha.uniswap.helpers.BIPS_BASE
import studio.zaha.uniswap.helpers.calculateMaximumInput
import studio.zaha.uniswap.helpers.calculateMinimumOutput
import studio.zaha.uniswap.helpers.decodeInt24FromInfo
import studio.zaha.uniswap.helpers.decodePositionInfo
import studio.zaha.uniswap.helpers.percentFromBips
import studio.zaha.uniswap.helpers.sortTokens
import studio.zaha.uniswap.sdk.UniswapSdk
import studio.zaha.uniswap.sdk.V4Contracts
import studio.zaha.uniswap.v4.Pool
import studio.zaha.uniswap.v4.encodeSqrtRatioX96
import studio.zaha.uniswap.v4.nearestUsableTick
import java.math.BigInteger

class HelpersTest {
    @Test
    fun `percentFromBips fraction`() {
        val percent = percentFromBips(500)
        assertTrue(percent.equalTo(Percent(500, BIPS_BASE)))
    }

    @Test
    fun `calculateMinimumOutput and calculateMaximumInput`() {
        assertEquals(BigInteger.valueOf(1_000_000), calculateMinimumOutput(BigInteger.valueOf(1_000_000), 0))
        assertEquals(BigInteger.valueOf(995_000), calculateMinimumOutput(BigInteger.valueOf(1_000_000), 50))
        assertEquals(BigInteger.ZERO, calculateMinimumOutput(BigInteger.valueOf(1_000_000), 10_000))
        assertEquals(BigInteger.valueOf(4), calculateMinimumOutput(BigInteger.valueOf(5), 33))

        assertEquals(BigInteger.valueOf(1_000_000), calculateMaximumInput(BigInteger.valueOf(1_000_000), 0))
        assertEquals(BigInteger.valueOf(1_005_000), calculateMaximumInput(BigInteger.valueOf(1_000_000), 50))
        assertEquals(BigInteger.valueOf(2_000_000), calculateMaximumInput(BigInteger.valueOf(1_000_000), 10_000))
        assertEquals(BigInteger.valueOf(5), calculateMaximumInput(BigInteger.valueOf(5), 33))
    }

    @Test
    fun `basis points validation messages`() {
        assertThrows(IllegalArgumentException::class.java) { percentFromBips(-1) }
            .also { assertTrue(it.message!!.startsWith("Invalid bps: -1.")) }
        assertThrows(IllegalArgumentException::class.java) { percentFromBips(10_001) }
        assertThrows(IllegalArgumentException::class.java) {
            calculateMinimumOutput(BigInteger.valueOf(1_000_000), -5)
        }
    }

    @Test
    fun `sortTokens lexicographic`() {
        val lower = "0x0000000000000000000000000000000000000001"
        val higher = "0x000000000000000000000000000000000000000a"
        assertEquals(lower to higher, sortTokens(higher, lower))
        val upper = "0x00000000000000000000000000000000000000AA"
        assertEquals(lower to upper, sortTokens(upper, lower))
    }

    @Test
    fun `decodeInt24FromInfo and decodePositionInfo`() {
        fun encodeInt24(value: Int): BigInteger =
            if (value < 0) BigInteger.valueOf(0x1000000L + value) else BigInteger.valueOf(value.toLong())

        assertEquals(42, decodeInt24FromInfo(encodeInt24(42), 0))
        assertEquals(-1, decodeInt24FromInfo(encodeInt24(-1), 0))

        val packed = BigInteger.ONE
            .or(encodeInt24(-120).shiftLeft(8))
            .or(encodeInt24(887).shiftLeft(32))
            .or(BigInteger("1234").shiftLeft(56))
        val decoded = decodePositionInfo(packed)
        assertEquals(1, decoded.hasSubscriber)
        assertEquals(-120, decoded.tickLower)
        assertEquals(887, decoded.tickUpper)
        assertEquals(BigInteger("1234"), decoded.poolId)
    }

    @Test
    fun `sdk create allows unsupported chain with custom contracts`() {
        val customContracts = V4Contracts(
            poolManager = "0x0000000000000000000000000000000000000001",
            positionManager = "0x0000000000000000000000000000000000000002",
            quoter = "0x0000000000000000000000000000000000000003",
            stateView = "0x0000000000000000000000000000000000000004",
            universalRouter = "0x0000000000000000000000000000000000000005",
            permit2 = "0x0000000000000000000000000000000000000006",
            weth = "0x0000000000000000000000000000000000000007",
        )
        val sdk = UniswapSdk.create(FakeEthRpc(), 999_999, studio.zaha.uniswap.sdk.UniswapSdkOptions(contracts = customContracts))
        assertEquals(customContracts.poolManager, sdk.getContractAddress("poolManager"))

        assertThrows(Exception::class.java) { UniswapSdk.create(FakeEthRpc(), 999_999) }
        assertThrows(IllegalArgumentException::class.java) { UniswapSdk.create(FakeEthRpc(), 0) }
        assertThrows(IllegalArgumentException::class.java) {
            UniswapSdk.create(FakeEthRpc(), 1, studio.zaha.uniswap.sdk.UniswapSdkOptions(defaultDeadline = 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            UniswapSdk.create(
                FakeEthRpc(), 1,
                studio.zaha.uniswap.sdk.UniswapSdkOptions(defaultSlippageTolerance = 10_001),
            )
        }.also {
            assertTrue(it.message!!.startsWith("Invalid defaultSlippageTolerance: 10001."))
        }
    }

    @Test
    fun `tick math known values`() {
        val q96 = BigInteger.ONE.shiftLeft(96)
        assertEquals(q96, studio.zaha.uniswap.v4.TickMath.getSqrtRatioAtTick(0))
        assertEquals(studio.zaha.uniswap.v4.TickMath.MIN_SQRT_RATIO, studio.zaha.uniswap.v4.TickMath.getSqrtRatioAtTick(studio.zaha.uniswap.v4.TickMath.MIN_TICK))
        assertEquals(studio.zaha.uniswap.v4.TickMath.MAX_SQRT_RATIO, studio.zaha.uniswap.v4.TickMath.getSqrtRatioAtTick(studio.zaha.uniswap.v4.TickMath.MAX_TICK))
        assertEquals(0, studio.zaha.uniswap.v4.TickMath.getTickAtSqrtRatio(q96))
        assertEquals(-887220, nearestUsableTick(studio.zaha.uniswap.v4.TickMath.MIN_TICK, 60))
        assertEquals(887220, nearestUsableTick(studio.zaha.uniswap.v4.TickMath.MAX_TICK, 60))
        assertEquals(q96, encodeSqrtRatioX96(BigInteger.ONE, BigInteger.ONE))
    }

    @Test
    fun `pool id matches unichain fixture`() {
        val ether = Ether.onChain(130)
        val usdc = Token(130, "0x078d782b760474a361dda0af3839290b0ef57ad6", 6, "USDC", "USDC")
        val poolId = Pool.getPoolId(ether, usdc, 500, 10, "0x0000000000000000000000000000000000000000")
        assertEquals(
            "0x3258f413c7a88cda2fa8709a589d221a80f6574f63df5a5b6774485d8acc39d9",
            poolId.lowercase(),
        )
    }
}
