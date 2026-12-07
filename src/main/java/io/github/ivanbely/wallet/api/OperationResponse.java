package io.github.ivanbely.wallet.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OperationResponse(
        UUID id,
        UUID walletId,
        OperationType type,
        BigDecimal amount,
        BigDecimal balanceAfter,
        UUID transferId,
        OffsetDateTime createdAt) {

    static OperationResponse from(Operation operation) {
        return new OperationResponse(operation.id(), operation.walletId(), operation.type(), operation.amount(),
                operation.balanceAfter(), operation.transferId(), operation.createdAt());
    }
}
