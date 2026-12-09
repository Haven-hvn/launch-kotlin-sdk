package studio.zaha.uniswap.flow

import studio.zaha.uniswap.core.MaxUint256
import studio.zaha.uniswap.eth.Abi
import studio.zaha.uniswap.eth.AbiType
import studio.zaha.uniswap.eth.BlockTag
import studio.zaha.uniswap.eth.EthRpc
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.sdk.WalletBatchCall
import java.math.BigInteger

/** ERC-20 helpers used by the flow controllers (wagmi readContract/writeContract equivalents). */

object Erc20 {
    fun balanceOfCalldata(account: String): String = Abi.encodeCall(
        "balanceOf(address)", listOf(AbiType.AddressT), listOf(account),
    )

    fun allowanceCalldata(owner: String, spender: String): String = Abi.encodeCall(
        "allowance(address,address)",
        listOf(AbiType.AddressT, AbiType.AddressT),
        listOf(owner, spender),
    )

    fun approveCalldata(spender: String, amount: BigInteger): String = Abi.encodeCall(
        "approve(address,uint256)",
        listOf(AbiType.AddressT, AbiType.UintT(256)),
        listOf(spender, amount),
    )

    fun buildApproveCall(token: String, spender: String, amount: BigInteger = MaxUint256): WalletBatchCall {
        require(!token.equals(Hex.ZERO_ADDRESS, ignoreCase = true)) { "Cannot approve native token" }
        return WalletBatchCall(to = token, data = approveCalldata(spender, amount), value = BigInteger.ZERO)
    }

    fun readBalance(rpc: EthRpc, token: String, account: String): BigInteger {
        val raw = rpc.ethCall(token, balanceOfCalldata(account), BlockTag.Latest)
        return Abi.decode(listOf(AbiType.UintT(256)), Hex.hexToBytes(raw))[0] as BigInteger
    }

    fun readAllowance(rpc: EthRpc, token: String, owner: String, spender: String): BigInteger {
        val raw = rpc.ethCall(token, allowanceCalldata(owner, spender), BlockTag.Latest)
        return Abi.decode(listOf(AbiType.UintT(256)), Hex.hexToBytes(raw))[0] as BigInteger
    }
}
