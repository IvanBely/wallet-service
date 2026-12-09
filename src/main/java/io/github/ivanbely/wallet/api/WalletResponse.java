package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Wallet;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * {@code available} = {@code balance} − {@code held}: what can be withdrawn, transferred or held right now.
 * {@code dailyLimit} and {@code dailyLimitRemaining} are null for a wallet without a limit; {@code debitedToday}
 * is what was withdrawn, transferred out or held today.
 */
public record WalletResponse(UUID id, BigDecimal balance, BigDecimal held, BigDecimal available, int creditShards,
                             BigDecimal dailyLimit, BigDecimal debitedToday, BigDecimal dailyLimitRemaining) {

    static WalletResponse from(Wallet wallet) {
        return new WalletResponse(wallet.id(), wallet.balance(), wallet.held(), wallet.available(),
                wallet.creditShards(), wallet.dailyLimit(), wallet.debitedToday(), wallet.dailyLimitRemaining());
    }
}
