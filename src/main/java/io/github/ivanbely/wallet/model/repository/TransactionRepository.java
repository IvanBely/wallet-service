package io.github.ivanbely.wallet.model.repository;

import io.github.ivanbely.wallet.model.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface TransactionRepository extends JpaRepository <Transaction, UUID> {
}

