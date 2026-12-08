package io.github.ivanbely.wallet;

import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.HoldNotActiveException;
import io.github.ivanbely.wallet.domain.HoldStatus;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.service.HoldService;
import io.github.ivanbely.wallet.service.TransferService;
import io.github.ivanbely.wallet.service.WalletService;
import io.github.ivanbely.wallet.ledger.Reconciliation;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.ivanbely.wallet.Reconciled.assertReconciled;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "wallet.holds.expiry.enabled=false")
@Import(TestcontainersConfiguration.class)
class ConcurrentHoldsTest {

    private static final BigDecimal ONE = new BigDecimal("1.00");
    private static final Duration TTL = Duration.ofMinutes(10);

    @Autowired
    WalletService walletService;

    @Autowired
    HoldService holdService;

    @Autowired
    TransferService transferService;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    Reconciliation reconciliation;

    @Test
    void parallelAuthorizationsNeverExceedAvailable() throws Exception {
        UUID walletId = walletWith("100.00");
        AtomicInteger succeeded = new AtomicInteger();

        runConcurrently(1_000, i -> () -> {
            try {
                holdService.authorize(walletId, ONE, TTL, key());
                succeeded.incrementAndGet();
            } catch (InsufficientFundsException ignored) {
                // expected once everything is reserved
            }
            return null;
        });

        assertThat(succeeded).hasValue(100);
        assertThat(walletService.get(walletId).held()).isEqualByComparingTo("100.00");
        assertThat(walletService.get(walletId).available()).isEqualByComparingTo("0.00");
    }

    @Test
    void captureAndVoidRaceHasOneWinnerPerHold() throws Exception {
        UUID walletId = walletWith("200.00");
        List<UUID> holds = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            holds.add(holdService.authorize(walletId, ONE, TTL, key()).value().id());
        }
        AtomicInteger losers = new AtomicInteger();

        runConcurrently(400, i -> () -> {
            UUID holdId = holds.get(i / 2);
            try {
                if (i % 2 == 0) {
                    holdService.capture(holdId, null);
                } else {
                    holdService.voidHold(holdId);
                }
            } catch (HoldNotActiveException e) {
                losers.incrementAndGet();
            }
            return null;
        });

        long captured = holds.stream().map(holdService::get).filter(h -> h.status() == HoldStatus.CAPTURED).count();
        long voided = holds.stream().map(holdService::get).filter(h -> h.status() == HoldStatus.VOIDED).count();
        assertThat(captured + voided).isEqualTo(200);
        assertThat(losers).hasValue(200);
        assertThat(walletService.get(walletId).held()).isEqualByComparingTo("0.00");
        assertThat(walletService.get(walletId).balance())
                .isEqualByComparingTo(new BigDecimal("200.00").subtract(BigDecimal.valueOf(captured)));
        assertReconciled(reconciliation);
    }

    @Test
    void parallelExpiryWorkersExpireEachHoldOnceWhileTransfersRun() throws Exception {
        List<UUID> wallets = new ArrayList<>();
        for (int w = 0; w < 20; w++) {
            UUID walletId = walletWith("1000.00");
            wallets.add(walletId);
            for (int h = 0; h < 15; h++) {
                holdService.authorize(walletId, ONE, TTL, key());
            }
        }
        OffsetDateTime later = OffsetDateTime.now(ZoneOffset.UTC).plus(TTL).plusMinutes(1);
        // other tests share the database and may leave active holds behind; all of them are due at 'later'
        long due = jdbc.sql("SELECT count(*) FROM holds WHERE status = 'ACTIVE' AND expires_at <= :later")
                .param("later", later).query(Long.class).single();
        AtomicInteger expired = new AtomicInteger();

        runConcurrently(400, i -> () -> {
            if (i < 8) {
                int batch;
                do {
                    batch = holdService.expireDue(later, 20);
                    expired.addAndGet(batch);
                } while (batch > 0);
            } else {
                UUID a = wallets.get(i % wallets.size());
                UUID b = wallets.get((i * 7 + 3) % wallets.size());
                if (!a.equals(b)) {
                    transferService.transfer(a, b, ONE, key());
                }
            }
            return null;
        });

        assertThat(due).isGreaterThanOrEqualTo(20 * 15);
        assertThat(expired.get()).isEqualTo(due);
        BigDecimal total = BigDecimal.ZERO;
        for (UUID walletId : wallets) {
            assertThat(walletService.get(walletId).held()).isEqualByComparingTo("0.00");
            total = total.add(walletService.get(walletId).balance());
        }
        assertThat(total).isEqualByComparingTo(new BigDecimal("20000.00"));
        assertReconciled(reconciliation);
    }

    private UUID walletWith(String amount) {
        UUID walletId = walletService.create().id();
        walletService.apply(walletId, OperationType.DEPOSIT, new BigDecimal(amount), key());
        return walletId;
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private interface Task {
        Callable<Void> at(int index);
    }

    private static void runConcurrently(int requests, Task task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(32)) {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                Callable<Void> body = task.at(i);
                results.add(pool.submit(() -> {
                    start.await();
                    return body.call();
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(60, TimeUnit.SECONDS);
            }
        }
    }
}
