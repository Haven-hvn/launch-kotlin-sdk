package studio.zaha.uniswap.permit2

import studio.zaha.uniswap.core.MaxUint160
import studio.zaha.uniswap.eth.Hex
import java.math.BigInteger

/** Port of the `@uniswap/permit2-sdk` AllowanceTransfer pieces the monorepo uses. */

data class PermitDetails(
    val token: String,
    val amount: BigInteger,
    val expiration: BigInteger,
    val nonce: BigInteger,
) {
    fun toMessageMap(): Map<String, Any?> = linkedMapOf(
        "token" to token,
        "amount" to amount.toString(),
        "expiration" to expiration.toString(),
        "nonce" to nonce.toString(),
    )
}

data class PermitBatch(
    val details: List<PermitDetails>,
    val spender: String,
    val sigDeadline: BigInteger,
) {
    fun toMessageMap(): Map<String, Any?> = linkedMapOf(
        "details" to details.map { it.toMessageMap() },
        "spender" to spender,
        "sigDeadline" to sigDeadline.toString(),
    )
}

/** v4-sdk BatchPermitOptions (`Permit2BatchSignature` in the monorepo). */
data class Permit2BatchSignature(
    val owner: String,
    val permitBatch: PermitBatch,
    val signature: String,
)

data class Eip712Domain(
    val name: String,
    val chainId: Int,
    val verifyingContract: String,
)

data class TypedDataField(val name: String, val type: String)

data class PermitTypedData(
    val domain: Eip712Domain,
    val types: Map<String, List<TypedDataField>>,
    val values: PermitBatch,
) {
    val primaryType: String = "PermitBatch"

    /** Message map with stringified bigints, mirroring the TS `toSign.message`. */
    val message: Map<String, Any?> get() = values.toMessageMap()
}

object AllowanceTransfer {
    private val PERMIT_DETAILS_FIELDS = listOf(
        TypedDataField("token", "address"),
        TypedDataField("amount", "uint160"),
        TypedDataField("expiration", "uint48"),
        TypedDataField("nonce", "uint48"),
    )

    val PERMIT_BATCH_TYPES: Map<String, List<TypedDataField>> = mapOf(
        "PermitBatch" to listOf(
            TypedDataField("details", "PermitDetails[]"),
            TypedDataField("spender", "address"),
            TypedDataField("sigDeadline", "uint256"),
        ),
        "PermitDetails" to PERMIT_DETAILS_FIELDS,
    )

    private val MaxUint48: BigInteger = BigInteger.ONE.shiftLeft(48).subtract(BigInteger.ONE)
    private val MaxUint256Local: BigInteger =
        BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE)

    fun getPermitData(permitBatch: PermitBatch, permit2Address: String, chainId: Int): PermitTypedData {
        require(permitBatch.sigDeadline <= MaxUint256Local) { "SIG_DEADLINE_OUT_OF_RANGE" }
        permitBatch.details.forEach { validatePermitDetails(it) }
        return PermitTypedData(
            domain = Eip712Domain(
                name = "Permit2",
                chainId = chainId,
                verifyingContract = permit2Address,
            ),
            types = PERMIT_BATCH_TYPES,
            values = permitBatch,
        )
    }

    private fun validatePermitDetails(details: PermitDetails) {
        require(details.nonce <= MaxUint48) { "NONCE_OUT_OF_RANGE" }
        require(details.amount <= MaxUint160) { "AMOUNT_OUT_OF_RANGE" }
        require(details.expiration <= MaxUint48) { "EXPIRATION_OUT_OF_RANGE" }
    }
}

/** MaxUint160 as decimal string (TS `MaxUint160.toString()` from permit2-sdk). */
val PERMIT2_MAX_UINT160_STRING: String = MaxUint160.toString()

fun String.isHexBytes(): Boolean = Hex.isHex(this)
