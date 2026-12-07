package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record OperationResponse(
        UUID id,
        UUID walletId,
        OperationType type,
        BigDecimal amount,
        BigDecimal balanceAfter,
        OffsetDateTime createdAt) {

    static OperationResponse from(Operation operation) {
        return new OperationResponse(operation.id(), operation.walletId(), operation.type(), operation.amount(),
                operation.balanceAfter(), operation.createdAt());
    }
}
