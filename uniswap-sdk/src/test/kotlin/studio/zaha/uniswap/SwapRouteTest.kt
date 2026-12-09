package studio.zaha.uniswap

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.swap.EMPTY_HOOK_DATA
import studio.zaha.uniswap.swap.RoutePathKey
import studio.zaha.uniswap.swap.SwapRouteHop
import studio.zaha.uniswap.swap.normalizeHookData
import studio.zaha.uniswap.swap.resolveSwapRouteExactInput
import studio.zaha.uniswap.swap.resolveSwapRouteExactOutput
import studio.zaha.uniswap.v4.PoolKey

class SwapRouteTest {
    @Test
    fun `normalizes missing hook data to empty bytes`() {
        assertArrayEquals(EMPTY_HOOK_DATA, normalizeHookData(null))
        assertEquals("0x", Hex.bytesToHex(EMPTY_HOOK_DATA))
    }

    @Test
    fun `preserves custom hook data for exact-input routes`() {
        val route = resolveSwapRouteExactInput(
            "0x0000000000000000000000000000000000000001",
            listOf(
                SwapRouteHop(
                    PoolKey(
                        "0x0000000000000000000000000000000000000001",
                        "0x0000000000000000000000000000000000000002",
                        500, 10, "0x00000000000000000000000000000000000000aa",
                    ),
                    Hex.hexToBytes("0x1234"),
                ),
                SwapRouteHop(
                    PoolKey(
                        "0x0000000000000000000000000000000000000002",
                        "0x0000000000000000000000000000000000000003",
                        3000, 60, Hex.ZERO_ADDRESS,
                    ),
                ),
            ),
        )
        assertEquals("0x0000000000000000000000000000000000000003", route.outputCurrency)
        assertEquals(
            listOf(
                RoutePathKey(
                    "0x0000000000000000000000000000000000000002",
                    500, 10, Hex.checksumAddress("0x00000000000000000000000000000000000000aa"), Hex.hexToBytes("0x1234"),
                ),
                RoutePathKey(
                    "0x0000000000000000000000000000000000000003",
                    3000, 60, Hex.ZERO_ADDRESS, EMPTY_HOOK_DATA,
                ),
            ),
            route.path.map {
                it.copy(
                    intermediateCurrency = Hex.checksumAddress(it.intermediateCurrency),
                    hooks = Hex.checksumAddress(it.hooks),
                )
            },
        )
    }

    @Test
    fun `preserves custom hook data for exact-output routes`() {
        val route = resolveSwapRouteExactOutput(
            "0x0000000000000000000000000000000000000003",
            listOf(
                SwapRouteHop(
                    PoolKey(
                        "0x0000000000000000000000000000000000000001",
                        "0x0000000000000000000000000000000000000002",
                        500, 10, Hex.ZERO_ADDRESS,
                    ),
                ),
                SwapRouteHop(
                    PoolKey(
                        "0x0000000000000000000000000000000000000002",
                        "0x0000000000000000000000000000000000000003",
                        3000, 60, "0x00000000000000000000000000000000000000bb",
                    ),
                    Hex.hexToBytes("0xdeadbeef"),
                ),
            ),
        )
        assertEquals(Hex.checksumAddress("0x0000000000000000000000000000000000000001"), route.inputCurrency)
        assertEquals(2, route.path.size)
        assertEquals("0xdeadbeef", Hex.bytesToHex(route.path[1].hookData))
        assertEquals("0x00000000000000000000000000000000000000bb", route.path[1].hooks.lowercase())
        assertEquals("0x0000000000000000000000000000000000000002", route.path[1].intermediateCurrency.lowercase())
        assertEquals("0x0000000000000000000000000000000000000001", route.path[0].intermediateCurrency.lowercase())
        assertArrayEquals(EMPTY_HOOK_DATA, route.path[0].hookData)
    }
}
