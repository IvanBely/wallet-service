package io.github.ivanbely.wallet.domain;

import java.util.UUID;

public class WalletNotFoundException extends RuntimeException {

    public WalletNotFoundException(UUID walletId) {
        super("Wallet %s not found".formatted(walletId));
    }
}
