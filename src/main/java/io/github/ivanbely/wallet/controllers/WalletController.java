package io.github.ivanbely.wallet.controllers;

import io.github.ivanbely.wallet.dto.request.EditWalletRequest;
import io.github.ivanbely.wallet.exception.InsufficientFundsException;
import io.github.ivanbely.wallet.exception.InvalidJsonException;
import io.github.ivanbely.wallet.exception.WalletNotFoundException;
import io.github.ivanbely.wallet.model.Wallet;
import io.github.ivanbely.wallet.model.repository.WalletRepository;
import io.github.ivanbely.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class WalletController {
    private final WalletService walletService;

    @GetMapping("wallets/{WALLET_UUID}")
    public ResponseEntity<Wallet> getWalletBalance(@PathVariable UUID WALLET_UUID) {
        Wallet wallet = walletService.findById(WALLET_UUID);
        return ResponseEntity.ok(wallet);
    }
    @PostMapping("/")
    public ResponseEntity<String> crateWallet() {
        walletService.createWallet();
        return ResponseEntity.ok("Кошелек успешно создан");
    }
    @PostMapping("/wallet")
    public ResponseEntity<String> processTransaction(@RequestBody EditWalletRequest request) {
        walletService.editWallet(request);
        return ResponseEntity.ok("Кошелек успешно обновлен");
    }
}

