package io.github.ivanbely.wallet.domain;

import java.util.UUID;

public class HoldNotFoundException extends RuntimeException {

    public HoldNotFoundException(UUID holdId) {
        super("Hold %s not found".formatted(holdId));
    }
}
