package io.github.ivanbely.wallet.ledger;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A balanced set of postings: one business event as money moving between accounts. At most one of the
 * references is set; it points to the operation, transfer or hold the entry belongs to.
 */
public record LedgerEntry(UUID id, EntryType type, UUID operationId, UUID transferId, UUID holdId,
                          OffsetDateTime createdAt, List<Posting> postings) {

    public LedgerEntry {
        // zero lines carry no information and are rejected by the schema; a full capture has one
        postings = postings.stream().filter(p -> p.amount().signum() != 0).toList();
        BigDecimal total = postings.stream().map(Posting::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (postings.size() < 2 || total.signum() != 0) {
            throw new IllegalArgumentException("Unbalanced " + type + " entry: " + postings);
        }
    }
}
