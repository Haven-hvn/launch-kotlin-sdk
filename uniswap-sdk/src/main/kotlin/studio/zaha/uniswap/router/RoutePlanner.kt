package studio.zaha.uniswap.router

import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.permit2.PermitBatch

/** Port of the subset of `@uniswap/universal-router-sdk` used by the monorepo:
 * CommandType, RoutePlanner command packing, ROUTER_AS_RECIPIENT. */

const val ROUTER_AS_RECIPIENT: String = "0x0000000000000000000000000000000000000002"
const val SENDER_AS_RECIPIENT: String = "0x0000000000000000000000000000000000000001"

enum class CommandType(val code: Int) {
    V3_SWAP_EXACT_IN(0),
    V3_SWAP_EXACT_OUT(1),
    PERMIT2_TRANSFER_FROM(2),
    PERMIT2_PERMIT_BATCH(3),
    SWEEP(4),
    TRANSFER(5),
    PAY_PORTION(6),
    PAY_PORTION_FULL_PRECISION(7),
    V2_SWAP_EXACT_IN(8),
    V2_SWAP_EXACT_OUT(9),
    PERMIT2_PERMIT(10),
    WRAP_ETH(11),
    UNWRAP_WETH(12),
    PERMIT2_TRANSFER_FROM_BATCH(13),
    BALANCE_CHECK_ERC20(14),
    V4_SWAP(16),
    V3_POSITION_MANAGER_PERMIT(17),
    V3_POSITION_MANAGER_CALL(18),
    V4_INITIALIZE_POOL(19),
    V4_POSITION_MANAGER_CALL(20),
    EXECUTE_SUB_PLAN(33),
    ACROSS_V4_DEPOSIT_V3(64),
}

private const val ALLOW_REVERT_FLAG = 0x80

class RoutePlanner {
    private val commandBytes = mutableListOf<Byte>()
    val inputs: MutableList<ByteArray> = mutableListOf()

    /** Packed command bytes as 0x-hex (one byte per command, 0x80 = allow-revert). */
    val commandsHex: String get() = Hex.bytesToHex(commandBytes.toByteArray())
    val commands: ByteArray get() = commandBytes.toByteArray()

    fun addSubPlan(subplan: RoutePlanner): RoutePlanner {
        val encoded = Abi.encode(
            listOf(AbiType.BytesT, AbiType.ArrayT(AbiType.BytesT)),
            listOf(subplan.commands, subplan.inputs),
        )
        return addEncodedCommand(CommandType.EXECUTE_SUB_PLAN, encoded, allowRevert = true)
    }

    /**
     * Adds a command. [parameters] are encoded with the command's ABI definition;
     * for [CommandType.V4_SWAP] (Parser.V4Actions) the single parameter is taken
     * as pre-encoded bytes, exactly like upstream `createCommand`.
     */
    fun addCommand(type: CommandType, parameters: List<Any?>, allowRevert: Boolean = false): RoutePlanner {
        val encoded = encodeCommand(type, parameters)
        return addEncodedCommand(type, encoded, allowRevert)
    }

    fun addEncodedCommand(type: CommandType, encodedInput: ByteArray, allowRevert: Boolean = false): RoutePlanner {
        require(!allowRevert || type == CommandType.EXECUTE_SUB_PLAN) {
            "command type: ${type.code} cannot be allowed to revert"
        }
        inputs.add(encodedInput)
        val code = if (allowRevert) type.code or ALLOW_REVERT_FLAG else type.code
        commandBytes.add(code.toByte())
        return this
    }

    fun lastInput(): ByteArray =
        inputs.lastOrNull() ?: throw IllegalStateException("Missing encoded planner input.")

    companion object {
        private val PERMIT_DETAILS = AbiType.TupleT(
            listOf(
                AbiType.AddressT, AbiType.UintT(160), AbiType.UintT(48), AbiType.UintT(48),
            ),
        )
        private val PERMIT_BATCH_STRUCT = AbiType.TupleT(
            listOf(AbiType.ArrayT(PERMIT_DETAILS), AbiType.AddressT, AbiType.UintT(256)),
        )
        private val PERMIT_STRUCT = AbiType.TupleT(
            listOf(PERMIT_DETAILS, AbiType.AddressT, AbiType.UintT(256)),
        )

        fun encodeCommand(type: CommandType, parameters: List<Any?>): ByteArray = when (type) {
            CommandType.V4_SWAP -> parameters[0] as ByteArray
            CommandType.PERMIT2_PERMIT_BATCH -> Abi.encode(
                listOf(PERMIT_BATCH_STRUCT, AbiType.BytesT), parameters,
            )
            CommandType.PERMIT2_PERMIT -> Abi.encode(
                listOf(PERMIT_STRUCT, AbiType.BytesT), parameters,
            )
            CommandType.WRAP_ETH -> Abi.encode(
                listOf(AbiType.AddressT, AbiType.UintT(256)), parameters,
            )
            CommandType.UNWRAP_WETH -> Abi.encode(
                listOf(AbiType.AddressT, AbiType.UintT(256)), parameters,
            )
            CommandType.SWEEP -> Abi.encode(
                listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(256)), parameters,
            )
            CommandType.TRANSFER -> Abi.encode(
                listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(256)), parameters,
            )
            CommandType.PAY_PORTION -> Abi.encode(
                listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(256)), parameters,
            )
            CommandType.BALANCE_CHECK_ERC20 -> Abi.encode(
                listOf(AbiType.AddressT, AbiType.AddressT, AbiType.UintT(256)), parameters,
            )
            else -> throw IllegalArgumentException("Unsupported RoutePlanner command in this port: $type")
        }

        fun permitBatchToAbiValue(permitBatch: PermitBatch): List<Any?> = listOf(
            permitBatch.details.map { detail ->
                listOf(detail.token, detail.amount, detail.expiration, detail.nonce)
            },
            permitBatch.spender,
            permitBatch.sigDeadline,
        )
    }
}
