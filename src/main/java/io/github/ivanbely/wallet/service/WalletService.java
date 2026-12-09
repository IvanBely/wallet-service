package io.github.ivanbely.wallet.service;

import io.github.ivanbely.wallet.domain.DailyLimitExceededException;
import io.github.ivanbely.wallet.domain.Idempotent;
import io.github.ivanbely.wallet.domain.IdempotencyKeyReusedException;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.domain.Wallet;
import io.github.ivanbely.wallet.domain.WalletNotFoundException;
import io.github.ivanbely.wallet.ledger.Ledger;
import io.github.ivanbely.wallet.persistence.DuplicateKeyInsertException;
import io.github.ivanbely.wallet.persistence.OperationRepository;
import io.github.ivanbely.wallet.persistence.WalletRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class WalletService {

    private final WalletRepository wallets;
    private final Balances balances;
    private final OperationRepository operations;
    private final Ledger ledger;
    private final LimitCalendar calendar;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public WalletService(WalletRepository wallets, Balances balances, OperationRepository operations, Ledger ledger,
                         LimitCalendar calendar, TransactionTemplate transaction, Clock clock,
                         MeterRegistry meterRegistry) {
        this.wallets = wallets;
        this.balances = balances;
        this.operations = operations;
        this.ledger = ledger;
        this.calendar = calendar;
        this.transaction = transaction;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Transactional
    public Wallet create() {
        return create(0, null);
    }

    @Transactional
    public Wallet create(int creditShards) {
        return create(creditShards, null);
    }

    /**
     * {@code creditShards} > 0 makes a wallet for heavy incoming traffic (see {@link Balances}); a non-null
     * {@code dailyLimit} caps withdrawals, outgoing transfers and holds per day.
     */
    @Transactional
    public Wallet create(int creditShards, BigDecimal dailyLimit) {
        UUID id = UUID.randomUUID();
        wallets.insert(id, creditShards, dailyLimit);
        return get(id);
    }

    @Transactional(readOnly = true)
    public Wallet get(UUID walletId) {
        return wallets.findById(walletId, calendar.today()).orElseThrow(() -> new WalletNotFoundException(walletId));
    }

    /** Sets the daily limit, or removes it with null. Takes effect for the next debit, today's spending included. */
    @Transactional
    public Wallet setDailyLimit(UUID walletId, BigDecimal dailyLimit) {
        if (!wallets.setDailyLimit(walletId, dailyLimit)) {
            throw new WalletNotFoundException(walletId);
        }
        return get(walletId);
    }

    @Transactional(readOnly = true)
    public List<Operation> history(UUID walletId, OffsetDateTime beforeCreatedAt, UUID beforeId, int limit) {
        if (!wallets.exists(walletId)) {
            throw new WalletNotFoundException(walletId);
        }
        return operations.findPage(walletId, beforeCreatedAt, beforeId, limit);
    }

    /**
     * Deposits or withdraws exactly once per idempotency key.
     *
     * <p>The balance change, the journal row and the ledger entry are written in one transaction. A known key is
     * answered with the
     * stored result before touching the balance. If two requests with the same new key race, the loser's
     * transaction is rolled back on the unique key (so its balance change is undone) and it returns the
     * winner's result. A rejection (e.g. insufficient funds) is checked against the key too: a retry of a
     * withdrawal that already succeeded must get the stored result, not a 409 because the money is now gone.
     *
     * <p>The transaction is opened with {@link TransactionTemplate} rather than {@code @Transactional} because the
     * lookups must run after the rollback, outside of it, in the same bean.
     */
    public Idempotent<Operation> apply(UUID walletId, OperationType type, BigDecimal amount, String idempotencyKey) {
        Optional<Idempotent<Operation>> known = replay(walletId, type, amount, idempotencyKey);
        if (known.isPresent()) {
            return known.get();
        }
        try {
            Operation operation = transaction.execute(status -> applyOnce(walletId, type, amount, idempotencyKey));
            count(type, "success");
            return new Idempotent<>(operation, false);
        } catch (DuplicateKeyInsertException e) {
            return replay(walletId, type, amount, idempotencyKey).orElseThrow();
        } catch (InsufficientFundsException | DailyLimitExceededException | WalletNotFoundException e) {
            Optional<Idempotent<Operation>> stored = replay(walletId, type, amount, idempotencyKey);
            if (stored.isPresent()) {
                return stored.get();
            }
            count(type, "rejected");
            throw e;
        }
    }

    private Optional<Idempotent<Operation>> replay(UUID walletId, OperationType type, BigDecimal amount,
                                                   String idempotencyKey) {
        return operations.findByIdempotencyKey(idempotencyKey).map(stored -> {
            if (!stored.sameRequestAs(walletId, type, amount)) {
                throw new IdempotencyKeyReusedException(idempotencyKey);
            }
            count(type, "replayed");
            return new Idempotent<>(stored, true);
        });
    }

    private Operation applyOnce(UUID walletId, OperationType type, BigDecimal amount, String idempotencyKey) {
        UUID operationId = UUID.randomUUID();
        OffsetDateTime now = Timestamps.now(clock);
        // the ledger entry goes first, before the balance update locks the wallet row: see Ledger
        if (type == OperationType.DEPOSIT) {
            ledger.deposit(walletId, amount, operationId, now);
        } else if (type == OperationType.WITHDRAW) {
            ledger.withdraw(walletId, amount, operationId, now);
        }
        BigDecimal balanceAfter = switch (type) {
            case DEPOSIT -> balances.credit(walletId, amount, () -> new WalletNotFoundException(walletId))
                    .orElse(null);
            case WITHDRAW -> balances.debit(walletId, amount)
                    .orElseThrow(() -> balances.refusal(walletId, amount));
            case TRANSFER_IN, TRANSFER_OUT, CAPTURE -> throw new IllegalArgumentException("Not a direct operation: " + type);
        };
        Operation operation = new Operation(operationId, walletId, type, amount, balanceAfter, null, null, now);
        operations.insert(operation, idempotencyKey);
        return operation;
    }

    private void count(OperationType type, String outcome) {
        meterRegistry.counter("wallet.operations", "type", type.name(), "outcome", outcome).increment();
    }
}
