package io.github.ivanbely.wallet.service;

import io.github.ivanbely.wallet.domain.DailyLimitExceededException;
import io.github.ivanbely.wallet.domain.Idempotent;
import io.github.ivanbely.wallet.domain.IdempotencyKeyReusedException;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.domain.SameWalletTransferException;
import io.github.ivanbely.wallet.domain.Transfer;
import io.github.ivanbely.wallet.domain.WalletNotFoundException;
import io.github.ivanbely.wallet.ledger.Ledger;
import io.github.ivanbely.wallet.persistence.DuplicateKeyInsertException;
import io.github.ivanbely.wallet.persistence.OperationRepository;
import io.github.ivanbely.wallet.persistence.TransferRepository;
import io.github.ivanbely.wallet.persistence.WalletRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class TransferService {

    private final WalletRepository wallets;
    private final Balances balances;
    private final OperationRepository operations;
    private final TransferRepository transfers;
    private final Ledger ledger;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public TransferService(WalletRepository wallets, Balances balances, OperationRepository operations,
                           TransferRepository transfers, Ledger ledger, TransactionTemplate transaction,
                           Clock clock, MeterRegistry meterRegistry) {
        this.wallets = wallets;
        this.balances = balances;
        this.operations = operations;
        this.transfers = transfers;
        this.ledger = ledger;
        this.transaction = transaction;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    /** Moves money between two wallets exactly once per idempotency key. */
    public Idempotent<Transfer> transfer(UUID from, UUID to, BigDecimal amount, String idempotencyKey) {
        if (from.equals(to)) {
            throw new SameWalletTransferException();
        }
        try {
            Transfer transfer = transaction.execute(status -> transferOnce(from, to, amount, idempotencyKey));
            count("success");
            return new Idempotent<>(transfer, false);
        } catch (DuplicateKeyInsertException e) {
            Transfer stored = transfers.findByIdempotencyKey(idempotencyKey).orElseThrow();
            if (!stored.sameRequestAs(from, to, amount)) {
                throw new IdempotencyKeyReusedException(idempotencyKey);
            }
            count("replayed");
            return new Idempotent<>(stored, true);
        } catch (InsufficientFundsException | DailyLimitExceededException | WalletNotFoundException e) {
            count("rejected");
            throw e;
        }
    }

    private Transfer transferOnce(UUID from, UUID to, BigDecimal amount, String idempotencyKey) {
        OffsetDateTime now = Timestamps.now(clock);
        Transfer transfer = new Transfer(UUID.randomUUID(), from, to, amount, now);
        // the ledger entry goes first, before the wallets are locked: see Ledger
        ledger.transfer(from, to, amount, transfer.id(), now);

        List<UUID> locked = wallets.lockInIdOrder(from, to);
        if (!locked.contains(from)) {
            throw new WalletNotFoundException(from);
        }
        if (!locked.contains(to)) {
            throw new WalletNotFoundException(to);
        }

        transfers.insert(transfer, idempotencyKey);

        BigDecimal fromBalance = balances.debit(from, amount)
                .orElseThrow(() -> balances.refusal(from, amount));
        BigDecimal toBalance = wallets.credit(to, amount).orElseThrow();

        operations.insert(new Operation(UUID.randomUUID(), from, OperationType.TRANSFER_OUT, amount, fromBalance,
                transfer.id(), null, now), null);
        operations.insert(new Operation(UUID.randomUUID(), to, OperationType.TRANSFER_IN, amount, toBalance,
                transfer.id(), null, now), null);
        return transfer;
    }

    private void count(String outcome) {
        meterRegistry.counter("wallet.transfers", "outcome", outcome).increment();
    }
}
