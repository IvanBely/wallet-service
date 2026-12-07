package io.github.ivanbely.wallet;

import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.persistence.OperationRepository;
import io.github.ivanbely.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Many requests hit the same wallet at once: the classic place to lose updates or overdraw. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ConcurrentOperationsTest {

    private static final int REQUESTS = 1_000;
    private static final int THREADS = 32;

    @Autowired
    WalletService walletService;

    @Autowired
    OperationRepository operations;

    @Test
    void parallelDepositsAreAllCounted() throws Exception {
        UUID walletId = walletService.create().id();

        runConcurrently(() -> walletService.apply(walletId, OperationType.DEPOSIT, new BigDecimal("1.00")));

        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("1000.00");
        assertThat(operations.countByWallet(walletId)).isEqualTo(REQUESTS);
    }

    @Test
    void parallelWithdrawalsNeverOverdraw() throws Exception {
        UUID walletId = walletService.create().id();
        walletService.apply(walletId, OperationType.DEPOSIT, new BigDecimal("500.00"));
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        runConcurrently(() -> {
            try {
                walletService.apply(walletId, OperationType.WITHDRAW, new BigDecimal("1.00"));
                succeeded.incrementAndGet();
            } catch (InsufficientFundsException e) {
                rejected.incrementAndGet();
            }
        });

        assertThat(succeeded).hasValue(500);
        assertThat(rejected).hasValue(500);
        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("0.00");
        assertThat(operations.countByWallet(walletId)).isEqualTo(1 + 500);
    }

    private static void runConcurrently(Runnable request) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < REQUESTS; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    request.run();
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
