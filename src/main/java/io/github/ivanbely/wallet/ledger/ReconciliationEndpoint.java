package io.github.ivanbely.wallet.ledger;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.stereotype.Component;

/**
 * {@code GET /actuator/reconciliation} runs a reconciliation now. An operations endpoint, not part of the public
 * API: in production the actuator sits on a separate management port that clients cannot reach.
 */
@Component
@Endpoint(id = "reconciliation")
public class ReconciliationEndpoint {

    private final Reconciliation reconciliation;

    public ReconciliationEndpoint(Reconciliation reconciliation) {
        this.reconciliation = reconciliation;
    }

    @ReadOperation
    public ReconciliationReport reconcile() {
        return reconciliation.run();
    }
}
