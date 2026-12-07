package io.github.ivanbely.wallet.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record Transfer(UUID id, UUID fromWalletId, UUID toWalletId, BigDecimal amount, OffsetDateTime createdAt) {

    public boolean sameRequestAs(UUID fromWalletId, UUID toWalletId, BigDecimal amount) {
        return this.fromWalletId.equals(fromWalletId) && this.toWalletId.equals(toWalletId)
                && this.amount.compareTo(amount) == 0;
    }
}
