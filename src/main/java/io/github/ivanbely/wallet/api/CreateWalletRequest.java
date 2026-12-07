package io.github.ivanbely.wallet.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** Optional body of wallet creation; {@code creditShards} > 0 for wallets with heavy incoming traffic. */
public record CreateWalletRequest(@Min(0) @Max(64) Integer creditShards) {
}
