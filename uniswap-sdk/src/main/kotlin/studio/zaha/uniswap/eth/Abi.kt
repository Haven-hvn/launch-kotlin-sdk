package studio.zaha.uniswap.eth

import java.math.BigInteger

/**
 * Minimal Ethereum ABI codec covering the types this SDK uses.
 *
 * Encoded values are plain Kotlin values:
 * address -> String (0x hex), uint/int -> BigInteger (Int/Long also accepted),
 * bool -> Boolean, bytes/bytesN -> ByteArray (hex String also accepted),
 * string -> String, tuple/array -> List<*>.
 *
 * Decoded values: address -> checksummed String, uint/int -> BigInteger,
 * bool -> Boolean, bytes/bytesN -> ByteArray, string -> String,
 * tuple/array -> List<*>.
 */
sealed interface AbiType {
    val isDynamic: Boolean
    fun staticSize(): Int

    data object AddressT : AbiType {
        override val isDynamic: Boolean = false
        override fun staticSize(): Int = 32
    }

    data object BoolT : AbiType {
        override val isDynamic: Boolean = false
        override fun staticSize(): Int = 32
    }

    data class UintT(val bits: Int) : AbiType {
        init { require(bits in 8..256 step 8) { "Invalid uint bits: $bits" } }
        override val isDynamic: Boolean = false
        override fun staticSize(): Int = 32
    }

    data class IntT(val bits: Int) : AbiType {
        init { require(bits in 8..256 step 8) { "Invalid int bits: $bits" } }
        override val isDynamic: Boolean = false
        override fun staticSize(): Int = 32
    }

    data class BytesNT(val size: Int) : AbiType {
        init { require(size in 1..32) { "Invalid bytesN size: $size" } }
        override val isDynamic: Boolean = false
        override fun staticSize(): Int = 32
    }

    data object BytesT : AbiType {
        override val isDynamic: Boolean = true
        override fun staticSize(): Int = 32
    }

    data object StringT : AbiType {
        override val isDynamic: Boolean = true
        override fun staticSize(): Int = 32
    }

    data class TupleT(val components: List<AbiType>) : AbiType {
        override val isDynamic: Boolean = components.any { it.isDynamic }
        override fun staticSize(): Int = components.sumOf { it.staticSize() }
    }

    data class ArrayT(val element: AbiType) : AbiType {
        override val isDynamic: Boolean = true
        override fun staticSize(): Int = 32
    }

    companion object {
        fun uint(bits: Int = 256): AbiType = UintT(bits)
        fun int(bits: Int = 256): AbiType = IntT(bits)
        fun bytesN(size: Int): AbiType = BytesNT(size)
        fun tuple(vararg components: AbiType): AbiType = TupleT(components.toList())
        fun arrayOf(element: AbiType): AbiType = ArrayT(element)
    }
}

object Abi {
    fun selectorOf(signature: String): ByteArray =
        Keccak256.hash(signature.toByteArray(Charsets.US_ASCII)).copyOfRange(0, 4)

    fun selectorHex(signature: String): String = Hex.bytesToHex(selectorOf(signature))

    fun encodeCall(signature: String, types: List<AbiType>, values: List<Any?>): String =
        Hex.bytesToHex(selectorOf(signature) + encode(types, values))

    fun encode(types: List<AbiType>, values: List<Any?>): ByteArray {
        require(types.size == values.size) { "ABI encode: types/values size mismatch" }
        val headSize = types.sumOf { if (it.isDynamic) 32 else it.staticSize() }
        val head = mutableListOf<ByteArray>()
        val tail = mutableListOf<ByteArray>()
        var tailOffset = headSize
        for ((type, value) in types.zip(values)) {
            if (type.isDynamic) {
                val encoded = encodeDynamic(type, value)
                head.add(Hex.bigIntegerTo32Bytes(BigInteger.valueOf(tailOffset.toLong())))
                tail.add(encoded)
                tailOffset += encoded.size
            } else {
                head.add(encodeStatic(type, value))
            }
        }
        val out = ByteArray(headSize + tail.sumOf { it.size })
        var pos = 0
        for (part in head + tail) {
            System.arraycopy(part, 0, out, pos, part.size)
            pos += part.size
        }
        return out
    }

    fun decode(types: List<AbiType>, data: ByteArray): List<Any?> {
        val out = ArrayList<Any?>(types.size)
        var headPos = 0
        for (type in types) {
            if (type.isDynamic) {
                val offset = Hex.bytes32ToBigInteger(data.copyOfRange(headPos, headPos + 32)).toInt()
                out.add(decodeDynamic(type, data, offset))
                headPos += 32
            } else {
                val size = type.staticSize()
                out.add(decodeStatic(type, data.copyOfRange(headPos, headPos + size)))
                headPos += size
            }
        }
        return out
    }

    fun decodeCall(types: List<AbiType>, hexData: String): List<Any?> =
        decode(types, Hex.hexToBytes(hexData))

    private fun encodeStatic(type: AbiType, value: Any?): ByteArray = when (type) {
        AbiType.AddressT -> {
            val addr = Hex.checkAddress(value as String)
            val out = ByteArray(32)
            System.arraycopy(Hex.hexToBytes(addr), 0, out, 12, 20)
            out
        }
        AbiType.BoolT -> Hex.bigIntegerTo32Bytes(if (value as Boolean) BigInteger.ONE else BigInteger.ZERO)
        is AbiType.UintT -> Hex.bigIntegerTo32Bytes(toBigInteger(value))
        is AbiType.IntT -> Hex.bigIntegerTo32Bytes(toBigInteger(value))
        is AbiType.BytesNT -> {
            val bytes = toByteArray(value)
            require(bytes.size <= type.size) { "bytes${type.size} value too long" }
            val out = ByteArray(32)
            System.arraycopy(bytes, 0, out, 0, bytes.size)
            out
        }
        is AbiType.TupleT -> {
            val values = value as List<*>
            require(values.size == type.components.size)
            if (type.components.any { it.isDynamic }) {
                encode(type.components, values)
            } else {
                val out = ByteArray(type.staticSize())
                var pos = 0
                for ((component, v) in type.components.zip(values)) {
                    val encoded = encodeStatic(component, v)
                    System.arraycopy(encoded, 0, out, pos, encoded.size)
                    pos += encoded.size
                }
                out
            }
        }
        else -> throw IllegalArgumentException("Not a static ABI type: $type")
    }

    private fun encodeDynamic(type: AbiType, value: Any?): ByteArray = when (type) {
        AbiType.BytesT -> encodeLengthPrefixed(toByteArray(value))
        AbiType.StringT -> encodeLengthPrefixed((value as String).toByteArray(Charsets.UTF_8))
        is AbiType.ArrayT -> {
            val elements = value as List<*>
            val lengthWord = Hex.bigIntegerTo32Bytes(BigInteger.valueOf(elements.size.toLong()))
            lengthWord + encode(List(elements.size) { type.element }, elements)
        }
        is AbiType.TupleT -> {
            val values = value as List<*>
            encode(type.components, values)
        }
        else -> throw IllegalArgumentException("Not a dynamic ABI type: $type")
    }

    private fun encodeLengthPrefixed(bytes: ByteArray): ByteArray {
        val paddedSize = ((bytes.size + 31) / 32) * 32
        val out = ByteArray(32 + paddedSize)
        System.arraycopy(
            Hex.bigIntegerTo32Bytes(BigInteger.valueOf(bytes.size.toLong())), 0, out, 0, 32,
        )
        System.arraycopy(bytes, 0, out, 32, bytes.size)
        return out
    }

    private fun decodeStatic(type: AbiType, word: ByteArray): Any? = when (type) {
        AbiType.AddressT -> Hex.checksumAddress("0x" + word.copyOfRange(12, 32).toHexString())
        AbiType.BoolT -> Hex.bytes32ToBigInteger(word) != BigInteger.ZERO
        is AbiType.UintT -> Hex.bytes32ToBigInteger(word)
        is AbiType.IntT -> Hex.wordToSignedBigInteger(word)
        is AbiType.BytesNT -> word.copyOfRange(0, type.size)
        is AbiType.TupleT -> {
            val out = ArrayList<Any?>(type.components.size)
            var pos = 0
            for (component in type.components) {
                if (component.isDynamic) {
                    val offset = Hex.bytes32ToBigInteger(word.copyOfRange(pos, pos + 32)).toInt()
                    out.add(decodeDynamic(component, word, offset))
                    pos += 32
                } else {
                    val size = component.staticSize()
                    out.add(decodeStatic(component, word.copyOfRange(pos, pos + size)))
                    pos += size
                }
            }
            out
        }
        else -> throw IllegalArgumentException("Not a static ABI type: $type")
    }

    private fun decodeDynamic(type: AbiType, data: ByteArray, offset: Int): Any? = when (type) {
        AbiType.BytesT -> {
            val length = Hex.bytes32ToBigInteger(data.copyOfRange(offset, offset + 32)).toInt()
            data.copyOfRange(offset + 32, offset + 32 + length)
        }
        AbiType.StringT -> {
            val length = Hex.bytes32ToBigInteger(data.copyOfRange(offset, offset + 32)).toInt()
            String(data.copyOfRange(offset + 32, offset + 32 + length), Charsets.UTF_8)
        }
        is AbiType.ArrayT -> {
            val length = Hex.bytes32ToBigInteger(data.copyOfRange(offset, offset + 32)).toInt()
            decode(List(length) { type.element }, data.copyOfRange(offset + 32, data.size))
        }
        is AbiType.TupleT -> decode(type.components, data.copyOfRange(offset, data.size))
        else -> throw IllegalArgumentException("Not a dynamic ABI type: $type")
    }

    fun toBigInteger(value: Any?): BigInteger = when (value) {
        is BigInteger -> value
        is Int -> BigInteger.valueOf(value.toLong())
        is Long -> BigInteger.valueOf(value)
        is String -> BigInteger(value)
        else -> throw IllegalArgumentException("Cannot convert to BigInteger: $value")
    }

    fun toByteArray(value: Any?): ByteArray = when (value) {
        is ByteArray -> value
        is String -> Hex.hexToBytes(value)
        else -> throw IllegalArgumentException("Cannot convert to ByteArray: $value")
    }
}

/** Convenience builders for the tuple decoders used throughout the SDK. */
fun List<Any?>.addr(index: Int): String = this[index] as String
fun List<Any?>.bigint(index: Int): java.math.BigInteger = this[index] as java.math.BigInteger
fun List<Any?>.intAt(index: Int): Int = bigint(index).toInt()
fun List<Any?>.boolAt(index: Int): Boolean = this[index] as Boolean
fun List<Any?>.bytesAt(index: Int): ByteArray = this[index] as ByteArray
fun List<Any?>.stringAt(index: Int): String = this[index] as String
@Suppress("UNCHECKED_CAST")
fun List<Any?>.tupleAt(index: Int): List<Any?> = this[index] as List<Any?>
@Suppress("UNCHECKED_CAST")
fun List<Any?>.listAt(index: Int): List<Any?> = this[index] as List<Any?>
