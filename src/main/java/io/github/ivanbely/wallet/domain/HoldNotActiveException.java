package io.github.ivanbely.wallet.domain;

import java.util.UUID;

public class HoldNotActiveException extends RuntimeException {

    public HoldNotActiveException(UUID holdId, HoldStatus status) {
        super("Hold %s is %s".formatted(holdId, status));
    }
}
