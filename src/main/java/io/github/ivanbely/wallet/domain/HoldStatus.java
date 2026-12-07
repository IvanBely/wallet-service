package io.github.ivanbely.wallet.domain;

/** ACTIVE is the only state a hold can leave; the other three are final. */
public enum HoldStatus {
    ACTIVE,
    CAPTURED,
    VOIDED,
    EXPIRED
}
