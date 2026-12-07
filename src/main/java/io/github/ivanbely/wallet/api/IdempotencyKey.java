package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Idempotent;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.function.Function;

final class IdempotencyKey {

    static final String HEADER = "Idempotency-Key";
    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private IdempotencyKey() {
    }

    /** First execution answers 201; a replay answers 200 with the stored body and a marker header. */
    static <T, R> ResponseEntity<R> respond(Idempotent<T> result, Function<T, R> body) {
        if (result.replayed()) {
            return ResponseEntity.ok().header(REPLAYED_HEADER, "true").body(body.apply(result.value()));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(body.apply(result.value()));
    }
}
