package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Transfer;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record TransferResponse(UUID id, UUID fromWalletId, UUID toWalletId, BigDecimal amount,
                               OffsetDateTime createdAt) {

    static TransferResponse from(Transfer transfer) {
        return new TransferResponse(transfer.id(), transfer.fromWalletId(), transfer.toWalletId(), transfer.amount(),
                transfer.createdAt());
    }
}
