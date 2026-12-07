package io.github.ivanbely.wallet.persistence;

/** Thrown inside a transaction when a row with the same idempotency key already exists; rolls the transaction back. */
public class DuplicateKeyInsertException extends RuntimeException {

    public DuplicateKeyInsertException() {
        super(null, null, false, false);
    }
}
