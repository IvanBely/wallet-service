package io.github.ivanbely.wallet;

import io.github.ivanbely.wallet.domain.Idempotent;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.persistence.OperationRepository;
import io.github.ivanbely.wallet.service.TransferService;
import io.github.ivanbely.wallet.service.WalletService;
import io.github.ivanbely.wallet.ledger.Reconciliation;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

import static io.github.ivanbely.wallet.Reconciled.assertReconciled;
import static org.assertj.core.api.Assertions.assertThat;

/** Many requests hit the same wallets at once: the classic place to lose updates, overdraw or deadlock. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ConcurrentOperationsTest {

    private static final int REQUESTS = 1_000;
    private static final int THREADS = 32;
    private static final BigDecimal ONE = new BigDecimal("1.00");

    @Autowired
    WalletService walletService;

    @Autowired
    TransferService transferService;

    @Autowired
    OperationRepository operations;

    @Autowired
    Reconciliation reconciliation;

    @Test
    void parallelDepositsAreAllCounted() throws Exception {
        UUID walletId = walletService.create().id();

        runConcurrently(REQUESTS, i -> walletService.apply(walletId, OperationType.DEPOSIT, ONE, key()));

        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("1000.00");
        assertThat(operations.countByWallet(walletId)).isEqualTo(REQUESTS);
    }

    @Test
    void parallelWithdrawalsNeverOverdraw() throws Exception {
        UUID walletId = walletService.create().id();
        walletService.apply(walletId, OperationType.DEPOSIT, new BigDecimal("500.00"), key());
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        runConcurrently(REQUESTS, i -> {
            try {
                walletService.apply(walletId, OperationType.WITHDRAW, ONE, key());
                succeeded.incrementAndGet();
            } catch (InsufficientFundsException e) {
                rejected.incrementAndGet();
            }
        });

        assertThat(succeeded).hasValue(500);
        assertThat(rejected).hasValue(500);
        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("0.00");
        assertThat(operations.countByWallet(walletId)).isEqualTo(1 + 500);
        assertReconciled(reconciliation);
    }

    @Test
    void oppositeTransfersDoNotDeadlock() throws Exception {
        UUID a = walletService.create().id();
        UUID b = walletService.create().id();
        walletService.apply(a, OperationType.DEPOSIT, new BigDecimal("1000.00"), key());
        walletService.apply(b, OperationType.DEPOSIT, new BigDecimal("1000.00"), key());

        runConcurrently(REQUESTS, i -> {
            if (i % 2 == 0) {
                transferService.transfer(a, b, ONE, key());
            } else {
                transferService.transfer(b, a, ONE, key());
            }
        });

        assertThat(walletService.get(a).balance()).isEqualByComparingTo("1000.00");
        assertThat(walletService.get(b).balance()).isEqualByComparingTo("1000.00");
        assertReconciled(reconciliation);
    }

    @Test
    void concurrentRetriesWithOneKeyApplyOnce() throws Exception {
        UUID walletId = walletService.create().id();
        String key = key();
        Set<UUID> returnedIds = ConcurrentHashMap.newKeySet();
        AtomicInteger replays = new AtomicInteger();

        runConcurrently(100, i -> {
            Idempotent<Operation> result = walletService.apply(walletId, OperationType.DEPOSIT,
                    new BigDecimal("10.00"), key);
            returnedIds.add(result.value().id());
            if (result.replayed()) {
                replays.incrementAndGet();
            }
        });

        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("10.00");
        assertThat(returnedIds).hasSize(1);
        assertThat(replays).hasValue(99);
        assertReconciled(reconciliation);
    }

    @Test
    void concurrentRetriesOfAWithdrawalThatDrainsTheWalletAllGetItsResult() throws Exception {
        UUID walletId = walletService.create().id();
        walletService.apply(walletId, OperationType.DEPOSIT, new BigDecimal("100.00"), key());
        String key = key();
        Set<UUID> returnedIds = ConcurrentHashMap.newKeySet();

        runConcurrently(100, i -> returnedIds.add(
                walletService.apply(walletId, OperationType.WITHDRAW, new BigDecimal("60.00"), key).value().id()));

        assertThat(returnedIds).hasSize(1);
        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("40.00");
        assertReconciled(reconciliation);
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static void runConcurrently(int requests, IntConsumer request) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                int index = i;
                results.add(pool.submit(() -> {
                    start.await();
                    request.accept(index);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(60, TimeUnit.SECONDS);
            }
        }
    }
}
