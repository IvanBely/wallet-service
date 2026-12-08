package io.github.ivanbely.wallet.ledger;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static io.github.ivanbely.wallet.ledger.Account.AVAILABLE;
import static io.github.ivanbely.wallet.ledger.Account.EXTERNAL;
import static io.github.ivanbely.wallet.ledger.Account.HELD;
import static io.github.ivanbely.wallet.ledger.Account.SETTLEMENT;
import static io.github.ivanbely.wallet.ledger.Posting.system;
import static io.github.ivanbely.wallet.ledger.Posting.wallet;

/**
 * Double-entry records of every balance change. Must be called inside the transaction that changes the
 * balance, so either both are committed or neither: that is what makes reconciliation meaningful.
 *
 * <p>On the hot paths (deposit, withdrawal, transfer, authorize) the entry is written <em>before</em> the
 * balance update. The wallet row stays locked from that update until commit, and requests to one wallet queue on
 * that lock, so its throughput is one over the time the lock is held. Writing the entry first keeps the insert
 * and the balance check of the entry out of that window. If the update then fails (no funds, no wallet), the
 * transaction rolls back and takes the entry with it. Capture, void and expiry write the entry last: they first
 * have to win the hold's state transition, and a capture that turns out to be a replay must not leave an entry.
 *
 * <p>Folding credit shards into the wallet row moves nothing between accounts (the money was AVAILABLE in a
 * shard and stays AVAILABLE), so it has no entry.
 */
@Component
public class Ledger {

    private final LedgerRepository entries;

    public Ledger(LedgerRepository entries) {
        this.entries = entries;
    }

    public void deposit(UUID walletId, BigDecimal amount, UUID operationId, OffsetDateTime at) {
        record(EntryType.DEPOSIT, operationId, null, null, at,
                system(EXTERNAL, amount.negate()),
                wallet(walletId, AVAILABLE, amount));
    }

    public void withdraw(UUID walletId, BigDecimal amount, UUID operationId, OffsetDateTime at) {
        record(EntryType.WITHDRAW, operationId, null, null, at,
                wallet(walletId, AVAILABLE, amount.negate()),
                system(EXTERNAL, amount));
    }

    public void transfer(UUID from, UUID to, BigDecimal amount, UUID transferId, OffsetDateTime at) {
        record(EntryType.TRANSFER, null, transferId, null, at,
                wallet(from, AVAILABLE, amount.negate()),
                wallet(to, AVAILABLE, amount));
    }

    public void authorize(UUID walletId, BigDecimal amount, UUID holdId, OffsetDateTime at) {
        record(EntryType.AUTHORIZE, null, null, holdId, at,
                wallet(walletId, AVAILABLE, amount.negate()),
                wallet(walletId, HELD, amount));
    }

    /** Takes {@code captured} out of the hold to SETTLEMENT and returns the rest of {@code reserved}. */
    public void capture(UUID walletId, BigDecimal reserved, BigDecimal captured, UUID holdId, OffsetDateTime at) {
        record(EntryType.CAPTURE, null, null, holdId, at,
                wallet(walletId, HELD, reserved.negate()),
                wallet(walletId, AVAILABLE, reserved.subtract(captured)),
                system(SETTLEMENT, captured));
    }

    /** Returns a voided or expired reservation to the wallet. */
    public void release(EntryType type, UUID walletId, BigDecimal amount, UUID holdId, OffsetDateTime at) {
        if (type != EntryType.VOID && type != EntryType.EXPIRE) {
            throw new IllegalArgumentException("Not a release: " + type);
        }
        record(type, null, null, holdId, at,
                wallet(walletId, HELD, amount.negate()),
                wallet(walletId, AVAILABLE, amount));
    }

    private void record(EntryType type, UUID operationId, UUID transferId, UUID holdId, OffsetDateTime at,
                        Posting... postings) {
        entries.insert(new LedgerEntry(UUID.randomUUID(), type, operationId, transferId, holdId, at,
                List.of(postings)));
    }
}
