package io.github.ivanbely.wallet.api;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/** {@code amount} is optional: without it the whole hold is captured. */
public record CaptureRequest(@Positive @Digits(integer = 17, fraction = 2) BigDecimal amount) {
}
