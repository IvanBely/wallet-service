package io.github.ivanbely.wallet.service;

import io.github.ivanbely.wallet.domain.DailyLimitExceededException;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.WalletNotFoundException;
import io.github.ivanbely.wallet.persistence.WalletRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 *
 * <p>Debits and holds also count against the wallet's daily limit, in the same statement.
 */
@Component
public class Balances {

    private final WalletRepository wallets;
    private final LimitCalendar calendar;

    public Balances(WalletRepository wallets, LimitCalendar calendar) {
        this.wallets = wallets;
        this.calendar = calendar;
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
        LocalDate today = calendar.today();
        Optional<BigDecimal> balance = wallets.debitIfSufficient(walletId, amount, today);
        if (balance.isPresent()) {
            return balance;
        }
        wallets.foldCreditShards(walletId);
        return wallets.debitIfSufficient(walletId, amount, today);
    }

    /** Reserves if the available amount allows, folding parked credits first when needed; see {@link #debit}. */
    public boolean reserve(UUID walletId, BigDecimal amount) {
        LocalDate today = calendar.today();
        if (wallets.reserveIfAvailable(walletId, amount, today)) {
            return true;
        }
        wallets.foldCreditShards(walletId);
        return wallets.reserveIfAvailable(walletId, amount, today);
    }

    /**
     * The exception for a refused {@link #debit} or {@link #reserve}. Read after the refusal: missing funds win
     * over the limit, and if a concurrent deposit changed the picture in between, the refusal stands as missing
     * funds, which is what it was when it happened.
     */
    public RuntimeException refusal(UUID walletId, BigDecimal amount) {
        return wallets.debitState(walletId, calendar.today())
                .<RuntimeException>map(state -> state.available().compareTo(amount) >= 0 && !state.limitAllows(amount)
                        ? new DailyLimitExceededException(walletId)
                        : new InsufficientFundsException(walletId))
                .orElseGet(() -> new WalletNotFoundException(walletId));
    }
}
