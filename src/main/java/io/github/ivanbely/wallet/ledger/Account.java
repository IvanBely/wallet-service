package io.github.ivanbely.wallet.ledger;

/**
 * Ledger account kinds. AVAILABLE and HELD belong to a wallet; EXTERNAL and SETTLEMENT stand for the outside
 * world and have no wallet. Amounts are signed: a positive posting adds to the account, a negative one takes
 * from it, and the postings of one entry sum to zero. So money flows from EXTERNAL into wallets, and the
 * EXTERNAL balance is minus everything ever deposited and not withdrawn.
 */
public enum Account {
    /** What the wallet can spend: its balance minus held, including credits parked in shards. */
    AVAILABLE,
    /** Reserved by active holds. */
    HELD,
    /** Counterparty of deposits and withdrawals. */
    EXTERNAL,
    /** Where captured holds go (the merchant side of a payment). */
    SETTLEMENT;

    public boolean ownedByWallet() {
        return this == AVAILABLE || this == HELD;
    }
}
