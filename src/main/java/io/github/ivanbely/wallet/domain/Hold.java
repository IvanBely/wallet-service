package io.github.ivanbely.wallet.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record Hold(
        UUID id,
        UUID walletId,
        BigDecimal amount,
        BigDecimal capturedAmount,
        HoldStatus status,
        OffsetDateTime expiresAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public boolean sameRequestAs(UUID walletId, BigDecimal amount) {
        return this.walletId.equals(walletId) && this.amount.compareTo(amount) == 0;
    }
}
