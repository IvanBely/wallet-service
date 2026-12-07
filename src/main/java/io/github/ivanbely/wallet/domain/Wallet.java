package io.github.ivanbely.wallet.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * {@code balance} includes credits still parked in shards; {@code held} is reserved by active holds and cannot
 * be spent until they are captured, voided or expire.
 */
public record Wallet(UUID id, BigDecimal balance, BigDecimal held, int creditShards, OffsetDateTime createdAt,
                     OffsetDateTime updatedAt) {

    public BigDecimal available() {
        return balance.subtract(held);
    }
}
