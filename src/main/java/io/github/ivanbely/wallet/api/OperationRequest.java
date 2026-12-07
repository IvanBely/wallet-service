package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.OperationType;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

public record OperationRequest(
        @NotNull OperationType type,
        @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount) {
}
