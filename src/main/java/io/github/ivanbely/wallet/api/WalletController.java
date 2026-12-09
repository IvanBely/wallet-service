package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.Wallet;
import io.github.ivanbely.wallet.service.WalletService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @PostMapping
    public ResponseEntity<WalletResponse> create(@Valid @RequestBody(required = false) CreateWalletRequest request) {
        int creditShards = request == null || request.creditShards() == null ? 0 : request.creditShards();
        Wallet wallet = walletService.create(creditShards, request == null ? null : request.dailyLimit());
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(wallet.id()).toUri();
        return ResponseEntity.created(location).body(WalletResponse.from(wallet));
    }

    @GetMapping("/{walletId}")
    public WalletResponse get(@PathVariable UUID walletId) {
        return WalletResponse.from(walletService.get(walletId));
    }

    @PutMapping("/{walletId}/daily-limit")
    public WalletResponse setDailyLimit(@PathVariable UUID walletId, @Valid @RequestBody DailyLimitRequest request) {
        return WalletResponse.from(walletService.setDailyLimit(walletId, request.dailyLimit()));
    }

    @PostMapping("/{walletId}/operations")
    public ResponseEntity<OperationResponse> apply(
            @PathVariable UUID walletId,
            @RequestHeader(IdempotencyKey.HEADER) @NotBlank @Size(max = 64) String idempotencyKey,
            @Valid @RequestBody OperationRequest request) {
        return IdempotencyKey.respond(
                walletService.apply(walletId, request.type(), request.amount(), idempotencyKey),
                OperationResponse::from);
    }

    @GetMapping("/{walletId}/operations")
    public OperationPage history(@PathVariable UUID walletId,
                                 @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
                                 @RequestParam(required = false) String cursor) {
        Cursor position = cursor == null ? null : Cursor.decode(cursor);
        List<Operation> page = walletService.history(walletId,
                position == null ? null : position.createdAt(),
                position == null ? null : position.id(),
                limit + 1);
        boolean hasMore = page.size() > limit;
        List<Operation> items = hasMore ? page.subList(0, limit) : page;
        String next = hasMore ? Cursor.after(items.getLast()).encode() : null;
        return new OperationPage(items.stream().map(OperationResponse::from).toList(), next);
    }
}
