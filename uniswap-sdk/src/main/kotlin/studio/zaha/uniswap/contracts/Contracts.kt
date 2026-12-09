package studio.zaha.uniswap.contracts

/**
 * Port of the `hookmate` contract tables (getUniswapContracts / getSupportedChains)
 * and the `@uniswap/universal-router-sdk` WETH_ADDRESS table.
 */

class UnsupportedChainError(chainId: Int?) :
    RuntimeException("Unsupported Chain: ${chainId ?: "Unknown"}")

data class NativeCurrencyInfo(
    val name: String,
    val symbol: String,
    val decimals: Int,
)

data class ChainInfo(
    val id: Int,
    val name: String,
    val nativeCurrency: NativeCurrencyInfo,
)

data class V4ContractAddresses(
    val poolManager: String,
    val positionManager: String,
    val stateView: String,
    val quoter: String,
)

data class UtilityContractAddresses(
    val permit2: String,
    val universalRouter: String,
)

data class HookmateContracts(
    val v4: V4ContractAddresses,
    val utility: UtilityContractAddresses,
)

const val PERMIT2_ADDRESS: String = "0x000000000022D473030F116dDEE9F6B43aC78BA3"

object Hookmate {
    // viem chain ids: 1 mainnet, 130 unichain, 10 optimism, 8453 base, 42161 arbitrum,
    // 137 polygon, 81457 blast, 7777777 zora, 480 worldchain, 57073 ink, 1868 soneium,
    // 43114 avalanche, 56 bsc, 42220 celo, 143 monad, 1301 unichainSepolia, 11155111 sepolia,
    // 84532 baseSepolia, 421614 arbitrumSepolia.
    private val supportedChains = listOf(
        ChainInfo(1, "Ethereum", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(130, "Unichain", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(10, "OP Mainnet", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(8453, "Base", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(42161, "Arbitrum One", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(137, "Polygon", NativeCurrencyInfo("Matic Token", "MATIC", 18)),
        ChainInfo(81457, "Blast", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(7777777, "Zora", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(480, "Worldchain", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(57073, "Ink", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(1868, "Soneium", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(43114, "Avalanche C-Chain", NativeCurrencyInfo("Avalanche", "AVAX", 18)),
        ChainInfo(56, "BNB Smart Chain", NativeCurrencyInfo("BNB", "BNB", 18)),
        ChainInfo(42220, "Celo", NativeCurrencyInfo("Celo", "CELO", 18)),
        ChainInfo(143, "Monad", NativeCurrencyInfo("Monad", "MON", 18)),
        ChainInfo(1301, "Unichain Sepolia", NativeCurrencyInfo("Ether", "ETH", 18)),
        ChainInfo(11155111, "Sepolia", NativeCurrencyInfo("Sepolia Ether", "ETH", 18)),
        ChainInfo(84532, "Base Sepolia", NativeCurrencyInfo("Base Sepolia Ether", "ETH", 18)),
        ChainInfo(421614, "Arbitrum Sepolia", NativeCurrencyInfo("Arbitrum Sepolia Ether", "ETH", 18)),
    )

    private val poolManagerAddresses = mapOf(
        1 to "0x000000000004444c5dc75cB358380D2e3dE08A90",
        130 to "0x1f98400000000000000000000000000000000004",
        10 to "0x9a13f98cb987694c9f086b1f5eb990eea8264ec3",
        8453 to "0x498581ff718922c3f8e6a244956af099b2652b2b",
        42161 to "0x360e68faccca8ca495c1b759fd9eee466db9fb32",
        137 to "0x67366782805870060151383f4bbff9dab53e5cd6",
        81457 to "0x1631559198a9e474033433b2958dabc135ab6446",
        7777777 to "0x0575338e4c17006ae181b47900a84404247ca30f",
        480 to "0xb1860d529182ac3bc1f51fa2abd56662b7d13f33",
        57073 to "0x360e68faccca8ca495c1b759fd9eee466db9fb32",
        1868 to "0x360e68faccca8ca495c1b759fd9eee466db9fb32",
        43114 to "0x06380c0e0912312b5150364b9dc4542ba0dbbc85",
        56 to "0x28e2ea090877bf75740558f6bfb36a5ffee9e9df",
        42220 to "0x288dc841A52FCA2707c6947B3A777c5E56cd87BC",
        143 to "0x188d586ddcf52439676ca21a244753fa19f9ea8e",
        1301 to "0x00b036b58a818b1bc34d502d3fe730db729e62ac",
        11155111 to "0xE03A1074c86CFeDd5C142C4F04F1a1536e203543",
        84532 to "0x05E73354cFDd6745C338b50BcFDfA3Aa6fA03408",
        421614 to "0xFB3e0C6F74eB1a21CC1Da29aeC80D2Dfe6C9a317",
    )

    private val positionManagerAddresses = mapOf(
        1 to "0xbd216513d74c8cf14cf4747e6aaa6420ff64ee9e",
        130 to "0x4529a01c7a0410167c5740c487a8de60232617bf",
        10 to "0x3c3ea4b57a46241e54610e5f022e5c45859a1017",
        8453 to "0x7c5f5a4bbd8fd63184577525326123b519429bdc",
        42161 to "0xd88f38f930b7952f2db2432cb002e7abbf3dd869",
        137 to "0x1ec2ebf4f37e7363fdfe3551602425af0b3ceef9",
        81457 to "0x4ad2f4cca2682cbb5b950d660dd458a1d3f1baad",
        7777777 to "0xf66c7b99e2040f0d9b326b3b7c152e9663543d63",
        480 to "0xc585e0f504613b5fbf874f21af14c65260fb41fa",
        57073 to "0x1b35d13a2e2528f192637f14b05f0dc0e7deb566",
        1868 to "0x1b35d13a2e2528f192637f14b05f0dc0e7deb566",
        43114 to "0xb74b1f14d2754acfcbbe1a221023a5cf50ab8acd",
        56 to "0x7a4a5c919ae2541aed11041a1aeee68f1287f95b",
        42220 to "0xf7965f3981e4d5bc383bfbcb61501763e9068ca9",
        143 to "0x5b7ec4a94ff9bedb700fb82ab09d5846972f4016",
        1301 to "0xf969aee60879c54baaed9f3ed26147db216fd664",
        11155111 to "0x429ba70129df741B2Ca2a85BC3A2a3328e5c09b4",
        84532 to "0x4b2c77d209d3405f41a037ec6c77f7f5b8e2ca80",
        421614 to "0xAc631556d3d4019C95769033B5E719dD77124BAc",
    )

    private val stateViewAddresses = mapOf(
        1 to "0x7ffe42c4a5deea5b0fec41c94c136cf115597227",
        130 to "0x86e8631a016f9068c3f085faf484ee3f5fdee8f2",
        10 to "0xc18a3169788f4f75a170290584eca6395c75ecdb",
        8453 to "0xa3c0c9b65bad0b08107aa264b0f3db444b867a71",
        42161 to "0x76fd297e2d437cd7f76d50f01afe6160f86e9990",
        137 to "0x5ea1bd7974c8a611cbab0bdcafcb1d9cc9b3ba5a",
        81457 to "0x12a88ae16f46dce4e8b15368008ab3380885df30",
        7777777 to "0x385785af07d63b50d0a0ea57c4ff89d06adf7328",
        480 to "0x51d394718bc09297262e368c1a481217fdeb71eb",
        57073 to "0x76fd297e2d437cd7f76d50f01afe6160f86e9990",
        1868 to "0x76fd297e2d437cd7f76d50f01afe6160f86e9990",
        43114 to "0xc3c9e198c735a4b97e3e683f391ccbdd60b69286",
        56 to "0xd13dd3d6e93f276fafc9db9e6bb47c1180aee0c4",
        42220 to "0xbc21f8720babf4b20d195ee5c6e99c52b76f2bfb",
        143 to "0x77395f3b2e73ae90843717371294fa97cc419d64",
        1301 to "0xc199f1072a74d4e905aba1a84d9a45e2546b6222",
        11155111 to "0xe1dd9c3fa50edb962e442f60dfbc432e24537e4c",
        84532 to "0x571291b572ed32ce6751a2cb2486ebee8defb9b4",
        421614 to "0x9d467fa9062b6e9b1a46e26007ad82db116c67cb",
    )

    private val quoterAddresses = mapOf(
        1 to "0x52f0e24d1c21c8a0cb1e5a5dd6198556bd9e1203",
        130 to "0x333e3c607b141b18ff6de9f258db6e77fe7491e0",
        10 to "0x1f3131a13296fb91c90870043742c3cdbff1a8d7",
        8453 to "0x0d5e0f971ed27fbff6c2837bf31316121532048d",
        42161 to "0x3972c00f7ed4885e145823eb7c655375d275a1c5",
        137 to "0xb3d5c3dfc3a7aebff71895a7191796bffc2c81b9",
        81457 to "0x6f71cdcb0d119ff72c6eb501abceb576fbf62bcf",
        7777777 to "0x5edaccc0660e0a2c44b06e07ce8b915e625dc2c6",
        480 to "0x55d235b3ff2daf7c3ede0defc9521f1d6fe6c5c0",
        57073 to "0x3972c00f7ed4885e145823eb7c655375d275a1c5",
        1868 to "0x3972c00f7ed4885e145823eb7c655375d275a1c5",
        43114 to "0xbe40675bb704506a3c2ccfb762dcfd1e979845c2",
        56 to "0x9f75dd27d6664c475b90e105573e550ff69437b0",
        42220 to "0x28566da1093609182dff2cb2a91cfd72e61d66cd",
        143 to "0xa222dd357a9076d1091ed6aa2e16c9742dd26891",
        1301 to "0x56dcd40a3f2d466f48e7f48bdbe5cc9b92ae4472",
        11155111 to "0x61b3f2011a92d183c7dbadbda940a7555ccf9227",
        84532 to "0x4a6513c898fe1b2d0e78d3b0e0a4a151589b1cba",
        421614 to "0x7de51022d70a725b508085468052e25e22b5c4c9",
    )

    private val universalRouterAddresses = mapOf(
        1 to "0x66a9893cc07d91d95644aedd05d03f95e1dba8af",
        130 to "0xef740bf23acae26f6492b10de645d6b98dc8eaf3",
        10 to "0x851116d9223fabed8e56c0e6b8ad0c31d98b3507",
        8453 to "0x6ff5693b99212da76ad316178a184ab56d299b43",
        42161 to "0xa51afafe0263b40edaef0df8781ea9aa03e381a3",
        137 to "0x1095692a6237d83c6a72f3f5efedb9a670c49223",
        81457 to "0xeabbcb3e8e415306207ef514f660a3f820025be3",
        7777777 to "0x3315ef7ca28db74abadc6c44570efdf06b04b020",
        480 to "0x8ac7bee993bb44dab564ea4bc9ea67bf9eb5e743",
        57073 to "0x112908dac86e20e7241b0927479ea3bf935d1fa0",
        1868 to "0x4cded7edf52c8aa5259a54ec6a3ce7c6d2a455df",
        43114 to "0x94b75331ae8d42c1b61065089b7d48fe14aa73b7",
        56 to "0x1906c1d672b88cd1b9ac7593301ca990f94eae07",
        42220 to "0xcb695bc5d3aa22cad1e6df07801b061a05a0233a",
        143 to "0x0d97dc33264bfc1c226207428a79b26757fb9dc3",
        1301 to "0xf70536b3bcc1bd1a972dc186a2cf84cc6da6be5d",
        11155111 to "0x3A9D48AB9751398BbFa63ad67599Bb04e4BdF98b",
        84532 to "0x492e6456d9528771018deb9e87ef7750ef184104",
        421614 to "0xefd1d4bd4cf1e86da286bb4cb1b8bced9c10ba47",
    )

    fun getSupportedChains(): List<ChainInfo> = supportedChains

    fun getUniswapContracts(chainId: Int): HookmateContracts {
        if (supportedChains.none { it.id == chainId }) {
            throw UnsupportedChainError(chainId)
        }
        return HookmateContracts(
            v4 = V4ContractAddresses(
                poolManager = poolManagerAddresses.getValue(chainId),
                positionManager = positionManagerAddresses.getValue(chainId),
                stateView = stateViewAddresses.getValue(chainId),
                quoter = quoterAddresses.getValue(chainId),
            ),
            utility = UtilityContractAddresses(
                permit2 = PERMIT2_ADDRESS,
                universalRouter = universalRouterAddresses.getValue(chainId),
            ),
        )
    }
}

/** Port of `@uniswap/universal-router-sdk`'s WETH_ADDRESS(chainId). */
object WethAddresses {
    private val table = mapOf(
        1 to "0xC02aaA39b223FE8D0A0e5C4F27eAD9083C756Cc2",
        5 to "0xb4fbf271143f4fbf7b91a5ded31805e42b2208d6",
        11155111 to "0xfFf9976782d46CC05630D1f6eBAb18b2324d6B14",
        137 to "0x0d500B1d8E8eF31E21C99d1Db9A6444d3ADf1270",
        80001 to "0x9c3C9283D3e44854697Cd22D3Faa240Cfb032889",
        10 to "0x4200000000000000000000000000000000000006",
        420 to "0x4200000000000000000000000000000000000006",
        42161 to "0x82aF49447D8a07e3bd95BD0d56f35241523fBab1",
        421613 to "0xe39Ab88f8A4777030A534146A9Ca3B52bd5D43A3",
        56 to "0xbb4CdB9CBd36B01bD1cBaEBF2De08d9173bc095c",
        43114 to "0xB31f66AA3C1e785363F0875A1B74E27b85FD66c7",
        84531 to "0x4200000000000000000000000000000000000006",
        8453 to "0x4200000000000000000000000000000000000006",
        81457 to "0x4300000000000000000000000000000000000004",
        7777777 to "0x4200000000000000000000000000000000000006",
        324 to "0x5aea5775959fbc2557cc8789bc1bf90a239d9a91",
        480 to "0x4200000000000000000000000000000000000006",
        1301 to "0x4200000000000000000000000000000000000006",
        130 to "0x4200000000000000000000000000000000000006",
        10143 to "0x760AfE86e5de5fa0Ee542fc7B7B713e1c5425701",
        84532 to "0x4200000000000000000000000000000000000006",
        1868 to "0x4200000000000000000000000000000000000006",
        143 to "0x3bd359C1119dA7Da1D913D1C4D2B7c461115433A",
        59144 to "0xe5D7C2a44FfDDf6b295A15c148167daaAf5Cf34f",
        196 to "0xe538905cf8410324e03A5A23C1c177a474D59b2b",
    )

    fun wethAddress(chainId: Int): String =
        table[chainId] ?: throw IllegalStateException("Universal Router not deployed on chain $chainId")
}

/** Port of the monorepo's `getChainById` util. */
fun getChainById(chainId: Int): ChainInfo =
    Hookmate.getSupportedChains().firstOrNull { it.id == chainId }
        ?: throw IllegalStateException("Unsupported Chain: $chainId")
