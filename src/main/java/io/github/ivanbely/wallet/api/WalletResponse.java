package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Wallet;

import java.math.BigDecimal;
import java.util.UUID;

/** {@code available} = {@code balance} − {@code held}: what can be withdrawn, transferred or held right now. */
public record WalletResponse(UUID id, BigDecimal balance, BigDecimal held, BigDecimal available, int creditShards) {

    static WalletResponse from(Wallet wallet) {
        return new WalletResponse(wallet.id(), wallet.balance(), wallet.held(), wallet.available(),
                wallet.creditShards());
    }
}
