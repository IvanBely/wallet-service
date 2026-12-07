package io.github.ivanbely.wallet.domain;

import java.util.UUID;

public class CaptureExceedsHoldException extends RuntimeException {

    public CaptureExceedsHoldException(UUID holdId) {
        super("Capture amount exceeds hold %s".formatted(holdId));
    }
}
