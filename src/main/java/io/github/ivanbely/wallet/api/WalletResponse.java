package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Wallet;

import java.math.BigDecimal;
import java.util.UUID;

public record WalletResponse(UUID id, BigDecimal balance) {

    static WalletResponse from(Wallet wallet) {
        return new WalletResponse(wallet.id(), wallet.balance());
    }
}
