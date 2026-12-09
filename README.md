# uniswap-sdk-kotlin

A Kotlin/JVM reimplementation of the
[uniswap-sdk-monorepo](https://github.com/ZahaStudio/uniswap-sdk-monorepo)
(TypeScript), covering Uniswap **v4** pool queries, token swaps, liquidity
management and Permit2 approvals, plus the React-hooks package's behaviour as
platform-agnostic coroutine controllers.

## Modules

| Module | Source of truth | Contents |
| --- | --- | --- |
| `:uniswap-sdk` | `packages/uniswap-sdk` (+ the parts of `@uniswap/v4-sdk`, `@uniswap/v3-sdk`, `@uniswap/sdk-core`, `@uniswap/permit2-sdk`, `@uniswap/universal-router-sdk` and `hookmate` it uses) | Pure-Kotlin/JVM SDK: Keccak-256, ABI codec, JSON-RPC (`HttpEthRpc`, Multicall3), contract tables, TickMath/SqrtPriceMath, Pool/Position math, V4Planner/V4PositionPlanner, PositionManager calldata builders, Universal Router RoutePlanner, Permit2 typed data, and the `UniswapSdk` facade. |
| `:uniswap-sdk-flow` | `packages/uniswap-sdk-react` | Coroutine controllers mirroring every hook (`useSwap` → `SwapController`, `useToken` → `TokenController`, …) over a small `Wallet` interface you implement with your wallet stack. |

## Usage

```kotlin
val rpc = HttpEthRpc("https://mainnet.unichain.org") // or your own EthRpc
val sdk = UniswapSdk.create(rpc, chainId = 42161)    // Arbitrum by default in apps

val pool = sdk.getPool(PoolKey(eth, usdc, 500, 10, Hex.ZERO_ADDRESS))
val quote = sdk.getQuote(
    SwapQuoteParams.ExactInput(
        route = listOf(SwapRouteHop(pool.poolKey)),
        currency = usdc,
        amount = BigInteger("1000000"),
    ),
)
val (calldata, value) = sdk.buildSwapCallData(
    BuildSwapCallDataArgs.ExactInput(
        route = listOf(SwapRoutePoolHop(pool)),
        recipient = account,
        currency = usdc,
        amount = BigInteger("1000000"),
        minAmountOut = quote.amountOut,
    ),
)
```

Calldata builders are pure (except deadline/block reads): `buildSwapCallData`,
`buildAddLiquidityCallData`, `buildRemoveLiquidityCallData`,
`buildCollectFeesCallData`, `preparePermit2BatchData`. Read methods
(`getPool`, `getTokens`, `getQuote`, `getTickInfo`, `getPosition`,
`getPositionInfo`, `getUncollectedFees`, `getPositionWithFees`,
`getPoolKeyFromPoolId`) go through the `EthRpc` interface, so tests can
substitute a fake transport.

For UI/state work, depend on `:uniswap-sdk-flow`, implement `Wallet`, and drive
the controllers (they expose `StateFlow<AsyncState<T>>` plus suspend actions
such as `executeAll()` / `executeBatch()`).

## Build & test

```bash
./gradlew test                 # hermetic unit + golden-calldata tests
./gradlew :uniswap-sdk:integrationTest   # live Unichain RPC @ pinned block 39629268
```

The Gradle build is tuned for small hosts (`gradle.properties`: 640 MB heap,
single worker, no daemon, in-process Kotlin compiler).

## Fidelity notes / adaptations

- Error messages, validation rules, cache behaviour (`token:` / `poolKey:`
  module-level caches), action/command encodings and slippage math mirror the
  TypeScript sources; golden calldata snapshots from the TS integration tests
  are asserted byte-for-byte.
- Basis-point inputs are `Int` in Kotlin (the TS `NaN`/fractional cases cannot
  occur); range validation messages are preserved.
- `Price` keeps sdk-core's `(base, quote, denominator, numerator)` constructor
  order.
- `BuildCallDataResult.value` keeps the upstream formats: hex strings from the
  PositionManager builders (`"0x00"`, `"0x5b685c31f8be"`), decimal strings from
  the swap builder.
- React/wagmi/TanStack Query become controllers + `Wallet`; query invalidation
  is surfaced via `onInvalidate` callbacks with the same query keys.
- `Pool.swap/getOutputAmount` (tick-provider simulation) is not ported: the
  monorepo never calls it (quoting goes through the on-chain Quoter).

## License

MIT (same as the source monorepo).
