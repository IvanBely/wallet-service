package io.github.ivanbely.wallet.api;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/**
 * Optional body of wallet creation: {@code creditShards} > 0 for wallets with heavy incoming traffic,
 * {@code dailyLimit} to cap withdrawals, outgoing transfers and holds per day.
 */
public record CreateWalletRequest(@Min(0) @Max(64) Integer creditShards,
                                  @Positive @Digits(integer = 17, fraction = 2) BigDecimal dailyLimit) {
}
