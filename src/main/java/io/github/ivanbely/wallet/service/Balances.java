package io.github.ivanbely.wallet.service;

import io.github.ivanbely.wallet.persistence.WalletRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Balance changes that know about credit shards. Must be called inside a transaction.
 *
 * <p>A hot wallet (say, a merchant receiving thousands of payments a second) can be created with N credit
 * shards: deposits then add to a random shard row instead of the wallet row, so they no longer queue on one
 * lock. Money in shards is folded into the balance lazily, only when a debit or a hold does not fit into what
 * the wallet row already has.
 */
@Component
public class Balances {

    private final WalletRepository wallets;

    public Balances(WalletRepository wallets) {
        this.wallets = wallets;
    }

    /**
     * @return the new balance, empty if the wallet is sharded (no exact balance without locking the wallet row)
         * @throws RuntimeException from {@code notFound} if there is no such wallet
     */
    public Optional<BigDecimal> credit(UUID walletId, BigDecimal amount,
                                       Supplier<RuntimeException> notFound) {
        Optional<BigDecimal> balance = wallets.creditUnsharded(walletId, amount);
        if (balance.isPresent()) {
            return balance;
        }
        int shards = wallets.creditShards(walletId).orElseThrow(notFound);
        wallets.creditShard(walletId, ThreadLocalRandom.current().nextInt(shards), amount);
        return Optional.empty();
    }

    /**
     * Debits if the available amount allows, folding parked credits first when needed.
     *
     * <p>The retry after the fold is unconditional: a concurrent request may have folded the shards (and left the
     * money in the wallet row) between our failed attempt and our fold, so "nothing moved" does not mean "no money".
     */
    public Optional<BigDecimal> debit(UUID walletId, BigDecimal amount) {
        Optional<BigDecimal> balance = wallets.debitIfSufficient(walletId, amount);
        if (balance.isPresent()) {
            return balance;
        }
        wallets.foldCreditShards(walletId);
        return wallets.debitIfSufficient(walletId, amount);
    }

    /** Reserves if the available amount allows, folding parked credits first when needed; see {@link #debit}. */
    public boolean reserve(UUID walletId, BigDecimal amount) {
        if (wallets.reserveIfAvailable(walletId, amount)) {
            return true;
        }
        wallets.foldCreditShards(walletId);
        return wallets.reserveIfAvailable(walletId, amount);
    }
}
