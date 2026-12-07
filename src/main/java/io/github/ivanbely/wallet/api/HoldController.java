package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.Idempotent;
import io.github.ivanbely.wallet.service.HoldService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.UUID;

@RestController
public class HoldController {

    private final HoldService holdService;
    private final Duration defaultTtl;
    private final Duration maxTtl;

    public HoldController(HoldService holdService,
                          @Value("${wallet.holds.default-ttl:15m}") Duration defaultTtl,
                          @Value("${wallet.holds.max-ttl:7d}") Duration maxTtl) {
        this.holdService = holdService;
        this.defaultTtl = defaultTtl;
        this.maxTtl = maxTtl;
    }

    @PostMapping("/api/v1/wallets/{walletId}/holds")
    public ResponseEntity<HoldResponse> authorize(
            @PathVariable UUID walletId,
            @RequestHeader(IdempotencyKey.HEADER) @NotBlank @Size(max = 64) String idempotencyKey,
            @Valid @RequestBody HoldRequest request) {
        Duration ttl = request.ttlSeconds() == null ? defaultTtl : Duration.ofSeconds(request.ttlSeconds());
        if (ttl.compareTo(maxTtl) > 0) {
            ttl = maxTtl;
        }
        return IdempotencyKey.respond(holdService.authorize(walletId, request.amount(), ttl, idempotencyKey),
                HoldResponse::from);
    }

    @GetMapping("/api/v1/holds/{holdId}")
    public HoldResponse get(@PathVariable UUID holdId) {
        return HoldResponse.from(holdService.get(holdId));
    }

    @PostMapping("/api/v1/holds/{holdId}/capture")
    public ResponseEntity<HoldResponse> capture(@PathVariable UUID holdId,
                                                @Valid @RequestBody(required = false) CaptureRequest request) {
        return finished(holdService.capture(holdId, request == null ? null : request.amount()));
    }

    @PostMapping("/api/v1/holds/{holdId}/void")
    public ResponseEntity<HoldResponse> voidHold(@PathVariable UUID holdId) {
        return finished(holdService.voidHold(holdId));
    }

    /** Capture and void change the state of an existing hold, so both first call and replay answer 200. */
    private static ResponseEntity<HoldResponse> finished(Idempotent<Hold> result) {
        var response = ResponseEntity.ok();
        if (result.replayed()) {
            response.header(IdempotencyKey.REPLAYED_HEADER, "true");
        }
        return response.body(HoldResponse.from(result.value()));
    }
}
