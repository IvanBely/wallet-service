package io.github.ivanbely.wallet.service;

import io.github.ivanbely.wallet.domain.CaptureExceedsHoldException;
import io.github.ivanbely.wallet.domain.DailyLimitExceededException;
import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.HoldNotActiveException;
import io.github.ivanbely.wallet.domain.HoldNotFoundException;
import io.github.ivanbely.wallet.domain.HoldStatus;
import io.github.ivanbely.wallet.domain.Idempotent;
import io.github.ivanbely.wallet.domain.IdempotencyKeyReusedException;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.domain.WalletNotFoundException;
import io.github.ivanbely.wallet.ledger.EntryType;
import io.github.ivanbely.wallet.ledger.Ledger;
import io.github.ivanbely.wallet.persistence.DuplicateKeyInsertException;
import io.github.ivanbely.wallet.persistence.HoldRepository;
import io.github.ivanbely.wallet.persistence.OperationRepository;
import io.github.ivanbely.wallet.persistence.WalletRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Two-phase payments, like a card authorization: money is first reserved (authorize), then taken (capture) or
 * given back (void). A reservation that is neither captured nor voided expires.
 *
 * <p>Lock order is always hold row, then wallet row(s). Expiry locks several wallets and does so in id order,
 * like transfers, so no combination of these operations can deadlock.
 */
@Service
public class HoldService {

    private final HoldRepository holds;
    private final WalletRepository wallets;
    private final Balances balances;
    private final OperationRepository operations;
    private final Ledger ledger;
    private final LimitCalendar calendar;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public HoldService(HoldRepository holds, WalletRepository wallets, Balances balances,
                       OperationRepository operations, Ledger ledger, LimitCalendar calendar,
                       TransactionTemplate transaction, Clock clock, MeterRegistry meterRegistry) {
        this.holds = holds;
        this.wallets = wallets;
        this.balances = balances;
        this.operations = operations;
        this.ledger = ledger;
        this.calendar = calendar;
        this.transaction = transaction;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Transactional(readOnly = true)
    public Hold get(UUID holdId) {
        return holds.findById(holdId).orElseThrow(() -> new HoldNotFoundException(holdId));
    }

    /** Reserves money exactly once per idempotency key; same key handling as {@link WalletService#apply}. */
    public Idempotent<Hold> authorize(UUID walletId, BigDecimal amount, Duration ttl, String idempotencyKey) {
        Optional<Idempotent<Hold>> known = replay(walletId, amount, idempotencyKey);
        if (known.isPresent()) {
            return known.get();
        }
        try {
            Hold hold = transaction.execute(status -> {
                UUID holdId = UUID.randomUUID();
                OffsetDateTime now = Timestamps.now(clock);
                // the ledger entry goes first, before the wallet row is locked: see Ledger
                ledger.authorize(walletId, amount, holdId, now);
                if (!balances.reserve(walletId, amount)) {
                    throw balances.refusal(walletId, amount);
                }
                Hold created = new Hold(holdId, walletId, amount, null, HoldStatus.ACTIVE, now.plus(ttl), now, now);
                holds.insert(created, idempotencyKey);
                return created;
            });
            count("authorize", "success");
            return new Idempotent<>(hold, false);
        } catch (DuplicateKeyInsertException e) {
            return replay(walletId, amount, idempotencyKey).orElseThrow();
        } catch (InsufficientFundsException | DailyLimitExceededException | WalletNotFoundException e) {
            Optional<Idempotent<Hold>> stored = replay(walletId, amount, idempotencyKey);
            if (stored.isPresent()) {
                return stored.get();
            }
            count("authorize", "rejected");
            throw e;
        }
    }

    private Optional<Idempotent<Hold>> replay(UUID walletId, BigDecimal amount, String idempotencyKey) {
        return holds.findByIdempotencyKey(idempotencyKey).map(stored -> {
            if (!stored.sameRequestAs(walletId, amount)) {
                throw new IdempotencyKeyReusedException(idempotencyKey);
            }
            count("authorize", "replayed");
            return new Idempotent<>(stored, true);
        });
    }

    /**
     * Takes {@code amount} (the whole hold if null) from the balance and releases the rest of the reservation.
     * Idempotent by state: capturing an already captured hold with the same amount returns it again.
     */
    public Idempotent<Hold> capture(UUID holdId, BigDecimal amount) {
        Idempotent<Hold> result = transaction.execute(status -> {
            Hold hold = get(holdId);
            BigDecimal captured = amount == null ? hold.amount() : amount;
            if (captured.compareTo(hold.amount()) > 0) {
                throw new CaptureExceedsHoldException(holdId);
            }
            OffsetDateTime now = Timestamps.now(clock);
            Optional<Hold> finished = holds.finish(holdId, HoldStatus.CAPTURED, captured, now);
            if (finished.isEmpty()) {
                Hold current = get(holdId);
                if (current.status() == HoldStatus.CAPTURED && current.capturedAmount().compareTo(captured) == 0) {
                    return new Idempotent<>(current, true);
                }
                throw new HoldNotActiveException(holdId, current.status());
            }
            BigDecimal balanceAfter = wallets.captureReserved(hold.walletId(), hold.amount(), captured,
                    calendar.dayOf(hold.createdAt()));
            operations.insert(new Operation(UUID.randomUUID(), hold.walletId(), OperationType.CAPTURE, captured,
                    balanceAfter, null, holdId, now), null);
            ledger.capture(hold.walletId(), hold.amount(), captured, holdId, now);
            return new Idempotent<>(finished.get(), false);
        });
        count("capture", result.replayed() ? "replayed" : "success");
        return result;
    }

    /** Releases the reservation. Idempotent by state: voiding a voided hold returns it again. */
    public Idempotent<Hold> voidHold(UUID holdId) {
        Idempotent<Hold> result = transaction.execute(status -> {
            OffsetDateTime now = Timestamps.now(clock);
            Optional<Hold> finished = holds.finish(holdId, HoldStatus.VOIDED, null, now);
            if (finished.isEmpty()) {
                Hold current = get(holdId);
                if (current.status() == HoldStatus.VOIDED) {
                    return new Idempotent<>(current, true);
                }
                throw new HoldNotActiveException(holdId, current.status());
            }
            Hold voided = finished.get();
            wallets.release(voided.walletId(), voided.amount(), calendar.dayOf(voided.createdAt()));
            ledger.release(EntryType.VOID, voided.walletId(), voided.amount(), holdId, now);
            return new Idempotent<>(voided, false);
        });
        count("void", result.replayed() ? "replayed" : "success");
        return result;
    }

    /**
     * Expires up to {@code batchSize} holds that are due at {@code now}, in one transaction.
     *
     * @return how many holds were expired
     */
    public int expireDue(OffsetDateTime now, int batchSize) {
        Integer expired = transaction.execute(status -> {
            List<Hold> due = holds.lockExpired(now, batchSize);
            if (due.isEmpty()) {
                return 0;
            }
            holds.markExpired(due.stream().map(Hold::id).toList(), now);
            // one release per wallet and day: the day decides which daily limit gets the money back
            Map<UUID, Map<LocalDate, BigDecimal>> releases = due.stream().collect(Collectors.groupingBy(Hold::walletId,
                    Collectors.groupingBy(hold -> calendar.dayOf(hold.createdAt()),
                            Collectors.reducing(BigDecimal.ZERO, Hold::amount, BigDecimal::add))));
            wallets.lockAllInIdOrder(releases.keySet());
            releases.forEach((walletId, byDay) ->
                    byDay.forEach((day, amount) -> wallets.release(walletId, amount, day)));
            due.forEach(hold -> ledger.release(EntryType.EXPIRE, hold.walletId(), hold.amount(), hold.id(), now));
            return due.size();
        });
        meterRegistry.counter("wallet.holds", "action", "expire", "outcome", "success").increment(expired);
        return expired;
    }

    private void count(String action, String outcome) {
        meterRegistry.counter("wallet.holds", "action", action, "outcome", outcome).increment();
    }
}
