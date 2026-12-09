package io.github.ivanbely.wallet.api;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/** {@code {"dailyLimit": 1000.00}} sets the limit, {@code {"dailyLimit": null}} removes it. */
public record DailyLimitRequest(@Positive @Digits(integer = 17, fraction = 2) BigDecimal dailyLimit) {
}
