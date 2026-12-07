package io.github.ivanbely.wallet.api;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/** {@code ttlSeconds} is optional; the configured default applies when it is absent. */
public record HoldRequest(
        @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount,
        @Min(1) @Max(604_800) Long ttlSeconds) {
}
