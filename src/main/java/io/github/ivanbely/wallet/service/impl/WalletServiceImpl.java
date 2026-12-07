package io.github.ivanbely.wallet.service.impl;

import io.github.ivanbely.wallet.exception.InsufficientFundsException;
import io.github.ivanbely.wallet.dto.request.EditWalletRequest;
import io.github.ivanbely.wallet.exception.InvalidJsonException;
import io.github.ivanbely.wallet.exception.WalletNotFoundException;
import io.github.ivanbely.wallet.model.OperationType;
import io.github.ivanbely.wallet.model.Transaction;
import io.github.ivanbely.wallet.model.Wallet;
import io.github.ivanbely.wallet.model.repository.TransactionRepository;
import io.github.ivanbely.wallet.model.repository.WalletRepository;
import io.github.ivanbely.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WalletServiceImpl implements WalletService {
    private final WalletRepository walletRepository;
    private final TransactionRepository transactionRepository;

    @Override
    @Transactional(readOnly = true)
    public Wallet findById (UUID walletId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new WalletNotFoundException("Кошелек не найден"));
        return wallet;
    }
    @Override
    @Transactional
    public void editWallet(EditWalletRequest request) throws WalletNotFoundException, InvalidJsonException, InsufficientFundsException {
        UUID walletId = request.getId();
        OperationType operationType = request.getOperationType();
        double amount = request.getAmount();

        if (walletId == null) {
            throw new InvalidJsonException("Не указан walletId кошелька");
        }

        if (operationType == null) {
            throw new InvalidJsonException("Не указан operationType");
        }

        if (amount <= 0) {
            throw new InvalidJsonException("Сумма не должна быть отрицательной");
        }

        Wallet wallet = findById(request.getId());

        if (OperationType.DEPOSIT.equals(operationType)) {
            wallet.setBalance(wallet.getBalance() + amount);
        } else if (OperationType.WITHDRAW.equals(operationType)) {
            if (wallet.getBalance() < amount) {
                throw new InsufficientFundsException("Недостаточно средств");
            }
            wallet.setBalance(wallet.getBalance() - amount);
        }
        walletRepository.save(wallet);
        saveTransaction(wallet, operationType.name(), amount);
    }
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveTransaction(Wallet wallet, String operationType, double amount) {
        Transaction transaction = new Transaction();
        transaction.setTransactionId(generateUUID());
        transaction.setWallet(wallet);
        transaction.setOperationType(operationType);
        transaction.setAmount(amount);
        transaction.setTimestamp(LocalDateTime.now());
        transactionRepository.save(transaction);
    }
    @Override
    public UUID generateUUID() {
        return UUID.randomUUID();
    }

    @Override
    @Transactional
    public void createWallet() {
        Wallet wallet = new Wallet();
        wallet.setWalletId(generateUUID());
        wallet.setBalance(0);
        walletRepository.save(wallet);
    }
}
