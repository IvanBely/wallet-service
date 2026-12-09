package io.github.ivanbely.wallet.domain;

import java.util.UUID;

public class DailyLimitExceededException extends RuntimeException {

    public DailyLimitExceededException(UUID walletId) {
        super("Wallet %s would exceed its daily debit limit".formatted(walletId));
    }
}
