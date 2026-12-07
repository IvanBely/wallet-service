package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.Wallet;
import io.github.ivanbely.wallet.service.WalletService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @PostMapping
    public ResponseEntity<WalletResponse> create() {
        Wallet wallet = walletService.create();
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(wallet.id()).toUri();
        return ResponseEntity.created(location).body(WalletResponse.from(wallet));
    }

    @GetMapping("/{walletId}")
    public WalletResponse get(@PathVariable UUID walletId) {
        return WalletResponse.from(walletService.get(walletId));
    }

    @PostMapping("/{walletId}/operations")
    public ResponseEntity<OperationResponse> apply(@PathVariable UUID walletId,
                                                   @Valid @RequestBody OperationRequest request) {
        Operation operation = walletService.apply(walletId, request.type(), request.amount());
        return ResponseEntity.status(201).body(OperationResponse.from(operation));
    }
}
