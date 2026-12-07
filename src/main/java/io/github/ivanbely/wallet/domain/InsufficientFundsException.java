package io.github.ivanbely.wallet.domain;

import java.util.UUID;

public class InsufficientFundsException extends RuntimeException {

    public InsufficientFundsException(UUID walletId) {
        super("Wallet %s has insufficient funds".formatted(walletId));
    }
}
