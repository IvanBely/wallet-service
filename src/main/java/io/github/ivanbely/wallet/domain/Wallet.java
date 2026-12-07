package io.github.ivanbely.wallet.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record Wallet(UUID id, BigDecimal balance, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
}
