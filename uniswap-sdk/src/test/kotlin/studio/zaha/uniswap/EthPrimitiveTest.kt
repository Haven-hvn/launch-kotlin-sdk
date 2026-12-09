package studio.zaha.uniswap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.eth.Keccak256
import java.math.BigInteger

class EthPrimitiveTest {
    @Test
    fun `keccak256 empty vector`() {
        assertEquals(
            "0xc5d2460186f7233c927e7db2dcc703c0e500b653ca82273b7bfad8045d85a470",
            Keccak256.hashHex(ByteArray(0)),
        )
    }

    @Test
    fun `keccak256 quick brown fox vector`() {
        assertEquals(
            "0x4d741b6f1eb29cb2a9b9911c82f56fa8d73b04959d3d9d222895df6c0b28aa15",
            Keccak256.hashHex("The quick brown fox jumps over the lazy dog".toByteArray()),
        )
    }

    @Test
    fun `function selectors match known values`() {
        assertEquals("0xdd46508f", Abi.selectorHex("modifyLiquidities(bytes,uint256)"))
        assertEquals("0xac9650d8", Abi.selectorHex("multicall(bytes[])"))
        assertEquals("0x095ea7b3", Abi.selectorHex("approve(address,uint256)"))
        assertEquals(
            "0x002a3e3a",
            Abi.selectorHex("permitBatch(address,((address,uint160,uint48,uint48)[],address,uint256),bytes)"),
        )
    }

    @Test
    fun `eip55 checksum`() {
        assertEquals(
            "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed",
            Hex.checksumAddress("0x5aaeb6053f3e94c9b9a09f33669435e7ef1beaed"),
        )
        assertEquals(
            "0xfB6916095ca1df60bB79Ce92cE3Ea74c37c5d359",
            Hex.checksumAddress("0xfb6916095ca1df60bb79ce92ce3ea74c37c5d359"),
        )
    }

    @Test
    fun `abi roundtrip static and dynamic`() {
        val types = listOf(
            AbiType.AddressT, AbiType.UintT(128), AbiType.IntT(24), AbiType.BytesT, AbiType.StringT,
        )
        val values = listOf(
            "0x0000000000000000000000000000000000000001",
            BigInteger("12345678901234567890"),
            BigInteger.valueOf(-200680),
            byteArrayOf(0x12, 0x34),
            "hello",
        )
        val encoded = Abi.encode(types, values)
        val decoded = Abi.decode(types, encoded)
        assertEquals(Hex.checksumAddress(values[0] as String), decoded[0])
        assertEquals(values[1], decoded[1])
        assertEquals(values[2], decoded[2])
        assertTrue((decoded[3] as ByteArray).contentEquals(values[3] as ByteArray))
        assertEquals("hello", decoded[4])
    }

    @Test
    fun `abi roundtrip nested array of tuples`() {
        val pathKey = AbiType.TupleT(
            listOf(
                AbiType.AddressT, AbiType.UintT(256), AbiType.IntT(24),
                AbiType.AddressT, AbiType.BytesT,
            ),
        )
        val swapStruct = AbiType.TupleT(
            listOf(AbiType.AddressT, AbiType.ArrayT(pathKey), AbiType.UintT(128), AbiType.UintT(128)),
        )
        val types = listOf(swapStruct)
        val values = listOf(
            listOf(
                "0x0000000000000000000000000000000000000001",
                listOf(
                    listOf(
                        "0x0000000000000000000000000000000000000002",
                        BigInteger.valueOf(500),
                        BigInteger.valueOf(10),
                        "0x00000000000000000000000000000000000000aa",
                        byteArrayOf(0x12, 0x34),
                    ),
                ),
                BigInteger.valueOf(1000),
                BigInteger.valueOf(995),
            ),
        )
        val decoded = Abi.decode(types, Abi.encode(types, values))
        val swap = decoded[0] as List<*>
        val path = swap[1] as List<*>
        val hop0 = path[0] as List<*>
        assertEquals(BigInteger.valueOf(500), hop0[1])
        assertEquals(BigInteger.valueOf(10), hop0[2])
        assertTrue((hop0[4] as ByteArray).contentEquals(byteArrayOf(0x12, 0x34)))
        assertEquals(BigInteger.valueOf(995), swap[3])
    }

    @Test
    fun `bigint hex is even length`() {
        assertEquals("0x00", Hex.bigintToHex(BigInteger.ZERO))
        assertEquals("0x5af3107a4000", Hex.bigintToHex(BigInteger("100000000000000")))
    }
}
