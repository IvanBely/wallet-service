package io.github.ivanbely.wallet.service;

import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.domain.Wallet;
import io.github.ivanbely.wallet.domain.WalletNotFoundException;
import io.github.ivanbely.wallet.persistence.OperationRepository;
import io.github.ivanbely.wallet.persistence.WalletRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class WalletService {

    private final WalletRepository wallets;
    private final OperationRepository operations;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public WalletService(WalletRepository wallets, OperationRepository operations, Clock clock,
                         MeterRegistry meterRegistry) {
        this.wallets = wallets;
        this.operations = operations;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Transactional
    public Wallet create() {
        return wallets.insert(UUID.randomUUID());
    }

    @Transactional(readOnly = true)
    public Wallet get(UUID walletId) {
        return wallets.findById(walletId).orElseThrow(() -> new WalletNotFoundException(walletId));
    }

    /**
     * Changes the balance and records the operation in one transaction: either both are stored
     * or neither is.
     */
    @Transactional
    public Operation apply(UUID walletId, OperationType type, BigDecimal amount) {
        try {
            BigDecimal balanceAfter = switch (type) {
                case DEPOSIT -> wallets.credit(walletId, amount)
                        .orElseThrow(() -> new WalletNotFoundException(walletId));
                case WITHDRAW -> wallets.debitIfSufficient(walletId, amount)
                        .orElseThrow(() -> wallets.exists(walletId)
                                ? new InsufficientFundsException(walletId)
                                : new WalletNotFoundException(walletId));
            };
            Operation operation = new Operation(UUID.randomUUID(), walletId, type, amount, balanceAfter, now());
            operations.insert(operation);
            count(type, "success");
            return operation;
        } catch (InsufficientFundsException | WalletNotFoundException e) {
            count(type, "rejected");
            throw e;
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private void count(OperationType type, String outcome) {
        meterRegistry.counter("wallet.operations", "type", type.name(), "outcome", outcome).increment();
    }
}
