package io.github.ivanbely.wallet.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.HoldStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record HoldResponse(UUID id, UUID walletId, BigDecimal amount, BigDecimal capturedAmount, HoldStatus status,
                           OffsetDateTime expiresAt, OffsetDateTime createdAt) {

    static HoldResponse from(Hold hold) {
        return new HoldResponse(hold.id(), hold.walletId(), hold.amount(), hold.capturedAmount(), hold.status(),
                hold.expiresAt(), hold.createdAt());
    }
}
