package io.github.ivanbely.wallet.service;

import io.github.ivanbely.wallet.dto.request.EditWalletRequest;
import io.github.ivanbely.wallet.model.Wallet;

import java.util.UUID;

public interface WalletService {
    void editWallet (EditWalletRequest request);
    Wallet findById (UUID walletId);
    void saveTransaction (Wallet wallet, String operationType, double amount);
    UUID generateUUID();

    void createWallet();
}
