package studio.zaha.uniswap.eth

import java.math.BigInteger

/** Lowercase hex without 0x prefix. */
fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }

/** Hex and address helpers (port of the viem utilities the TS SDK relies on). */
object Hex {
    const val ZERO_ADDRESS: String = "0x0000000000000000000000000000000000000000"

    private val ADDRESS_REGEX = Regex("^0x[0-9a-fA-F]{40}$")
    private val HEX_REGEX = Regex("^0x([0-9a-fA-F]{2})*$")

    fun isHex(value: String): Boolean = HEX_REGEX.matches(value)

    fun isAddress(value: String): Boolean = ADDRESS_REGEX.matches(value)

    fun checkAddress(value: String): String {
        require(isAddress(value)) { "Invalid address: $value" }
        return value
    }

    /** EIP-55 checksummed address. */
    fun checksumAddress(address: String): String {
        val lower = address.lowercase().removePrefix("0x")
        require(lower.length == 40) { "Invalid address: $address" }
        val hash = Keccak256.hash(lower.toByteArray(Charsets.US_ASCII)).toHexString()
        val sb = StringBuilder("0x")
        for (i in 0 until 40) {
            val c = lower[i]
            sb.append(if (c in '0'..'9' || hash[i] < '8') c else c.uppercaseChar())
        }
        return sb.toString()
    }

    /** Normalized (checksummed) form, like viem's `getAddress`. */
    fun normalizeAddress(address: String): String {
        checkAddress(address)
        return checksumAddress(address)
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.removePrefix("0x")
        require(clean.length % 2 == 0) { "Invalid hex: $hex" }
        return ByteArray(clean.length / 2) { i ->
            ((Character.digit(clean[2 * i], 16) shl 4) + Character.digit(clean[2 * i + 1], 16)).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String = "0x" + bytes.toHexString()

    fun bigIntegerTo32Bytes(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        val out = ByteArray(32)
        // BigInteger.toByteArray is two's complement; take the low 32 bytes for values in [0, 2^256)
        // and sign-extend negative values.
        if (value.signum() >= 0) {
            val src = if (bytes.size > 32) bytes.copyOfRange(bytes.size - 32, bytes.size) else bytes
            System.arraycopy(src, 0, out, 32 - src.size, src.size)
        } else {
            // sign extension: fill with 0xff then copy low bytes
            out.fill(0xFF.toByte())
            val src = bytes.copyOfRange(maxOf(0, bytes.size - 32), bytes.size)
            System.arraycopy(src, 0, out, 32 - src.size, src.size)
        }
        return out
    }

    fun bytes32ToBigInteger(bytes: ByteArray): BigInteger {
        require(bytes.size == 32)
        return BigInteger(bytes)
    }

    /** Big-endian unsigned interpretation of a 32-byte word as signed (two's complement). */
    fun wordToSignedBigInteger(bytes: ByteArray): BigInteger {
        require(bytes.size == 32)
        return BigInteger(bytes) // BigInteger(ByteArray) is two's complement big-endian
    }

    /** viem `pad(hex, {size: 32})`: left-pad with zero bytes to 32 bytes. */
    fun padTo32(hex: String): ByteArray {
        val bytes = hexToBytes(hex)
        require(bytes.size <= 32) { "Hex too long to pad to 32 bytes: $hex" }
        val out = ByteArray(32)
        System.arraycopy(bytes, 0, out, 32 - bytes.size, bytes.size)
        return out
    }

    /** viem `toHex(bigint)`: minimal even-length hex (`0` -> `0x00`). */
    fun bigintToHex(value: BigInteger): String {
        require(value.signum() >= 0) { "Negative bigint to hex: $value" }
        var hex = value.toString(16)
        if (hex.length % 2 == 1) hex = "0$hex"
        return "0x$hex"
    }

    /** Quantity hex encoding for JSON-RPC (no leading zeros, `0x0` for zero). */
    fun quantity(value: BigInteger): String {
        require(value.signum() >= 0)
        return "0x" + value.toString(16)
    }

    fun parseQuantity(hex: String): BigInteger = BigInteger(hex.removePrefix("0x"), 16)
}
