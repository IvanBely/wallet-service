package io.github.ivanbely.wallet.ledger;

import java.math.BigDecimal;
import java.util.UUID;

/** One line of a ledger entry; {@code walletId} is null for EXTERNAL and SETTLEMENT. */
public record Posting(UUID walletId, Account account, BigDecimal amount) {

    public Posting {
        if (account.ownedByWallet() != (walletId != null)) {
            throw new IllegalArgumentException(account + (walletId == null ? " needs a wallet" : " has no wallet"));
        }
    }

    public static Posting wallet(UUID walletId, Account account, BigDecimal amount) {
        return new Posting(walletId, account, amount);
    }

    public static Posting system(Account account, BigDecimal amount) {
        return new Posting(null, account, amount);
    }
}
