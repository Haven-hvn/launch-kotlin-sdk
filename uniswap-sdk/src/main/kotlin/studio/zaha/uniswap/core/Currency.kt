package studio.zaha.uniswap.core

import studio.zaha.uniswap.contracts.WethAddresses
import studio.zaha.uniswap.eth.Hex
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/** Port of the subset of `@uniswap/sdk-core` the TS monorepo (and the v4-sdk
 * position math it drives) actually uses: Fraction, Percent, CurrencyAmount,
 * Price, Currency/Token/NativeCurrency/Ether. */

val MaxUint256: BigInteger = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE)
val MaxUint160: BigInteger = BigInteger.ONE.shiftLeft(160).subtract(BigInteger.ONE)

open class Fraction(
    val numerator: BigInteger,
    val denominator: BigInteger = BigInteger.ONE,
) {
    val quotient: BigInteger get() = numerator.divide(denominator)
    val remainder: Fraction get() = Fraction(numerator.remainder(denominator), denominator)

    fun invert(): Fraction = Fraction(denominator, numerator)

    open fun add(other: Fraction): Fraction =
        if (denominator == other.denominator) {
            Fraction(numerator + other.numerator, denominator)
        } else {
            Fraction(
                numerator * other.denominator + other.numerator * denominator,
                denominator * other.denominator,
            )
        }

    open fun subtract(other: Fraction): Fraction =
        if (denominator == other.denominator) {
            Fraction(numerator - other.numerator, denominator)
        } else {
            Fraction(
                numerator * other.denominator - other.numerator * denominator,
                denominator * other.denominator,
            )
        }

    open fun multiply(other: Fraction): Fraction =
        Fraction(numerator * other.numerator, denominator * other.denominator)

    open fun divide(other: Fraction): Fraction =
        Fraction(numerator * other.denominator, denominator * other.numerator)

    fun lessThan(other: Fraction): Boolean =
        numerator * other.denominator < other.numerator * denominator

    fun lessThanOrEqualTo(other: Fraction): Boolean =
        numerator * other.denominator <= other.numerator * denominator

    fun equalTo(other: Fraction): Boolean =
        numerator * other.denominator == other.numerator * denominator

    fun greaterThan(other: Fraction): Boolean =
        numerator * other.denominator > other.numerator * denominator

    fun greaterThanOrEqualTo(other: Fraction): Boolean =
        numerator * other.denominator >= other.numerator * denominator

    val asFraction: Fraction get() = Fraction(numerator, denominator)

    open fun toSignificant(significantDigits: Int = 5): String {
        require(significantDigits > 0) { "$significantDigits is not positive." }
        val ctx = MathContext(significantDigits + 1, RoundingMode.HALF_UP)
        return BigDecimal(numerator).divide(BigDecimal(denominator), ctx)
            .stripTrailingZeros().toPlainString()
    }

    open fun toFixed(decimalPlaces: Int = 2): String {
        require(decimalPlaces >= 0) { "$decimalPlaces is negative." }
        return BigDecimal(numerator)
            .divide(BigDecimal(denominator), decimalPlaces, RoundingMode.HALF_UP)
            .toPlainString()
    }

    override fun toString(): String = "$numerator/$denominator"

    companion object {
        fun tryParseFraction(value: Any): Fraction = when (value) {
            is Fraction -> value
            is BigInteger -> Fraction(value)
            is Int -> Fraction(BigInteger.valueOf(value.toLong()))
            is Long -> Fraction(BigInteger.valueOf(value))
            is String -> Fraction(BigInteger(value))
            else -> throw IllegalArgumentException("Could not parse fraction")
        }
    }
}

class Percent(numerator: BigInteger, denominator: BigInteger = BigInteger.ONE) :
    Fraction(numerator, denominator) {
    constructor(bps: Int, denominator: Int) : this(BigInteger.valueOf(bps.toLong()), BigInteger.valueOf(denominator.toLong()))
    constructor(value: Int) : this(BigInteger.valueOf(value.toLong()), BigInteger.ONE)
    constructor(value: BigInteger) : this(value, BigInteger.ONE)

    override fun add(other: Fraction): Percent = Percent(
        Fraction(numerator, denominator).add(other).numerator,
        Fraction(numerator, denominator).add(other).denominator,
    )

    override fun subtract(other: Fraction): Percent {
        val result = Fraction(numerator, denominator).subtract(other)
        return Percent(result.numerator, result.denominator)
    }

    override fun multiply(other: Fraction): Percent {
        val result = Fraction(numerator, denominator).multiply(other)
        return Percent(result.numerator, result.denominator)
    }

    override fun divide(other: Fraction): Percent {
        val result = Fraction(numerator, denominator).divide(other)
        return Percent(result.numerator, result.denominator)
    }

    override fun toSignificant(significantDigits: Int): String =
        super.multiply(Fraction(BigInteger.valueOf(100))).toSignificant(significantDigits)

    override fun toFixed(decimalPlaces: Int): String =
        super.multiply(Fraction(BigInteger.valueOf(100))).toFixed(decimalPlaces)
}

class CurrencyAmount(
    val currency: Currency,
    numerator: BigInteger,
    denominator: BigInteger = BigInteger.ONE,
) : Fraction(numerator, denominator) {
    init {
        require(quotient <= MaxUint256) { "AMOUNT" }
    }

    val decimalScale: BigInteger =
        BigInteger.TEN.pow(currency.decimals)

    override fun add(other: Fraction): CurrencyAmount {
        other as CurrencyAmount
        require(currency.equalsCurrency(other.currency)) { "CURRENCY" }
        val added = super.add(other)
        return CurrencyAmount(currency, added.numerator, added.denominator)
    }

    override fun subtract(other: Fraction): CurrencyAmount {
        other as CurrencyAmount
        require(currency.equalsCurrency(other.currency)) { "CURRENCY" }
        val subtracted = super.subtract(other)
        return CurrencyAmount(currency, subtracted.numerator, subtracted.denominator)
    }

    override fun multiply(other: Fraction): CurrencyAmount {
        val multiplied = super.multiply(other)
        return CurrencyAmount(currency, multiplied.numerator, multiplied.denominator)
    }

    override fun divide(other: Fraction): CurrencyAmount {
        val divided = super.divide(other)
        return CurrencyAmount(currency, divided.numerator, divided.denominator)
    }

    /** Exact decimal string of `quotient / 10^decimals` (sdk-core `toExact`). */
    fun toExact(): String {
        val value = BigDecimal(quotient).divide(BigDecimal(decimalScale))
        return value.stripTrailingZeros().toPlainString()
    }

    override fun toSignificant(significantDigits: Int): String =
        super.divide(Fraction(decimalScale)).toSignificant(significantDigits)

    override fun toFixed(decimalPlaces: Int): String {
        require(decimalPlaces <= currency.decimals) { "DECIMALS" }
        return super.divide(Fraction(decimalScale)).toFixed(decimalPlaces)
    }

    val wrappedAmount: CurrencyAmount
        get() = if (currency.isToken) this
        else CurrencyAmount(currency.wrapped, numerator, denominator)

    companion object {
        fun fromRawAmount(currency: Currency, rawAmount: BigInteger): CurrencyAmount =
            CurrencyAmount(currency, rawAmount)

        fun fromFractionalAmount(
            currency: Currency,
            numerator: BigInteger,
            denominator: BigInteger,
        ): CurrencyAmount = CurrencyAmount(currency, numerator, denominator)
    }
}

/**
 * Minimal port of sdk-core Price (a Fraction with base/quote currencies).
 * NOTE: sdk-core's Price constructor order is (baseCurrency, quoteCurrency,
 * denominator, numerator) — the fraction value is numerator/denominator.
 */
class Price(
    val baseCurrency: Currency,
    val quoteCurrency: Currency,
    denominator: BigInteger,
    numerator: BigInteger,
) : Fraction(numerator, denominator) {
    override fun multiply(other: Fraction): Price =
        Price(baseCurrency, quoteCurrency, denominator * other.denominator, numerator * other.numerator)

    override fun divide(other: Fraction): Price =
        Price(baseCurrency, quoteCurrency, denominator * other.numerator, numerator * other.denominator)
}

abstract class Currency {
    abstract val chainId: Int
    abstract val decimals: Int
    abstract val symbol: String?
    abstract val name: String?
    abstract val isNative: Boolean
    abstract val wrapped: Token

    val isToken: Boolean get() = !isNative

    abstract fun equalsCurrency(other: Currency?): Boolean
    override abstract fun equals(other: Any?): Boolean
    override abstract fun hashCode(): Int
}

class Token(
    override val chainId: Int,
    address: String,
    override val decimals: Int,
    override val symbol: String? = null,
    override val name: String? = null,
) : Currency() {
    /** EIP-55 checksummed address (sdk-core `validateAndParseAddress`). */
    val address: String = Hex.checksumAddress(address)

    override val isNative: Boolean = false
    override val wrapped: Token get() = this

    override fun equalsCurrency(other: Currency?): Boolean =
        other is Token && chainId == other.chainId &&
            address.equals(other.address, ignoreCase = true)

    override fun equals(other: Any?): Boolean =
        other is Token && equalsCurrency(other)

    override fun hashCode(): Int =
        31 * chainId + address.lowercase().hashCode()

    /**
     * sdk-core Token.sortsBefore: same chain, different addresses,
     * lexicographic (case-insensitive) address comparison.
     */
    fun sortsBefore(other: Token): Boolean {
        require(chainId == other.chainId) { "CHAIN_ID" }
        require(!address.equals(other.address, ignoreCase = true)) { "ADDRESSES" }
        return address.lowercase() < other.address.lowercase()
    }

    override fun toString(): String = "Token($chainId, $address, $symbol)"
}

abstract class NativeCurrency : Currency() {
    override val isNative: Boolean = true
}

class Ether(override val chainId: Int) : NativeCurrency() {
    override val decimals: Int = 18
    override val symbol: String = "ETH"
    override val name: String = "Ether"

    override val wrapped: Token
        get() = Token(chainId, WethAddresses.wethAddress(chainId), 18, "WETH", "Wrapped Ether")

    override fun equalsCurrency(other: Currency?): Boolean =
        other != null && other.isNative && other.chainId == chainId

    override fun equals(other: Any?): Boolean =
        other is Ether && chainId == other.chainId

    override fun hashCode(): Int = 31 * chainId + 17

    override fun toString(): String = "Ether($chainId)"

    companion object {
        private val cache = mutableMapOf<Int, Ether>()

        @Synchronized
        fun onChain(chainId: Int): Ether = cache.getOrPut(chainId) { Ether(chainId) }
    }
}

/** v4-sdk sortsBefore: native currencies sort first, otherwise compare wrapped tokens. */
fun sortsBefore(currencyA: Currency, currencyB: Currency): Boolean {
    if (currencyA.isNative) return true
    if (currencyB.isNative) return false
    return currencyA.wrapped.sortsBefore(currencyB.wrapped)
}

/** v4-sdk currencyMap.toAddress: native -> zero address, else wrapped token address. */
fun currencyAddress(currency: Currency): String =
    if (currency.isNative) Hex.ZERO_ADDRESS else currency.wrapped.address

/** sdk-core sqrt (floor), used by encodeSqrtRatioX96. */
fun sqrtFloor(value: BigInteger): BigInteger {
    require(value.signum() >= 0) { "NEGATIVE" }
    return value.sqrt()
}
