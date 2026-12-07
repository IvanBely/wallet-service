package io.github.ivanbely.wallet.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record Operation(
        UUID id,
        UUID walletId,
        OperationType type,
        BigDecimal amount,
        BigDecimal balanceAfter,
        OffsetDateTime createdAt) {
}
