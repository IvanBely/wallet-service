package io.github.ivanbely.wallet;

import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.persistence.OperationRepository;
import io.github.ivanbely.wallet.service.HoldService;
import io.github.ivanbely.wallet.service.TransferService;
import io.github.ivanbely.wallet.service.WalletService;
import com.jayway.jsonpath.JsonPath;
import io.github.ivanbely.wallet.ledger.Reconciliation;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

import static io.github.ivanbely.wallet.Reconciled.assertReconciled;
import static org.assertj.core.api.Assertions.assertThat;

/** Hot wallets with credit shards: deposits spread over shard rows, debits fold them back when needed. */
@SpringBootTest(properties = "wallet.holds.expiry.enabled=false")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ShardedWalletTest {

    private static final BigDecimal ONE = new BigDecimal("1.00");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    WalletService walletService;

    @Autowired
    TransferService transferService;

    @Autowired
    HoldService holdService;

    @Autowired
    OperationRepository operations;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    Reconciliation reconciliation;

    @Test
    void depositsGoToShardsAndWithdrawalFoldsThem() throws Exception {
        MvcTestResult created = mvc.post().uri("/api/v1/wallets")
                .contentType(MediaType.APPLICATION_JSON).content("{\"creditShards\": 8}").exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED).bodyJson().extractingPath("$.creditShards").isEqualTo(8);
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        for (int i = 0; i < 10; i++) {
            assertThat(operation(id, "DEPOSIT", "10.00")).hasStatus(HttpStatus.CREATED)
                    .bodyJson().doesNotHavePath("$.balanceAfter");
        }
        assertThat(mvc.get().uri("/api/v1/wallets/{id}", id)).bodyJson()
                .extractingPath("$.balance").isEqualTo(100.0);
        assertThat(mainRowBalance(UUID.fromString(id))).isEqualByComparingTo("0.00");

        assertThat(operation(id, "WITHDRAW", "100.01")).hasStatus(HttpStatus.CONFLICT);
        assertThat(operation(id, "WITHDRAW", "70.00")).hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.balanceAfter").isEqualTo(30.0);
        assertThat(mainRowBalance(UUID.fromString(id))).isEqualByComparingTo("30.00");
        assertThat(parked(UUID.fromString(id))).isEqualByComparingTo("0.00");
    }

    @Test
    void rejectsTooManyShards() {
        assertThat(mvc.post().uri("/api/v1/wallets")
                .contentType(MediaType.APPLICATION_JSON).content("{\"creditShards\": 65}").exchange())
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.code").isEqualTo("validation-failed");
    }

    @Test
    void parallelDepositsSpreadOverShardsAndAreAllCounted() throws Exception {
        UUID walletId = walletService.create(16).id();

        runConcurrently(1_000, i -> walletService.apply(walletId, OperationType.DEPOSIT, ONE, key()));

        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("1000.00");
        assertThat(operations.countByWallet(walletId)).isEqualTo(1_000);
        Integer usedShards = jdbc.sql("SELECT count(*) FROM wallet_credit_shards WHERE wallet_id = :id AND amount > 0")
                .param("id", walletId).query(Integer.class).single();
        assertThat(usedShards).isGreaterThan(8);
    }

    @Test
    void parallelDepositsAndWithdrawalsNeverOverdraw() throws Exception {
        UUID walletId = walletService.create(8).id();
        AtomicInteger withdrawn = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        runConcurrently(1_500, i -> {
            if (i % 3 == 0) {
                walletService.apply(walletId, OperationType.DEPOSIT, ONE, key());
            } else {
                try {
                    walletService.apply(walletId, OperationType.WITHDRAW, ONE, key());
                    withdrawn.incrementAndGet();
                } catch (InsufficientFundsException e) {
                    rejected.incrementAndGet();
                }
            }
        });

        assertThat(withdrawn.get() + rejected.get()).isEqualTo(1_000);
        assertThat(withdrawn.get()).isLessThanOrEqualTo(500);
        BigDecimal expected = new BigDecimal(500 - withdrawn.get()).setScale(2);
        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo(expected);
        assertThat(operations.countByWallet(walletId)).isEqualTo(500 + withdrawn.get());
        assertReconciled(reconciliation);
    }

    @Test
    void transfersAndHoldsOnShardedWalletsDoNotDeadlock() throws Exception {
        UUID hot = walletService.create(8).id();
        UUID a = walletService.create().id();
        UUID b = walletService.create(4).id();
        walletService.apply(a, OperationType.DEPOSIT, new BigDecimal("1000.00"), key());
        walletService.apply(b, OperationType.DEPOSIT, new BigDecimal("1000.00"), key());
        walletService.apply(hot, OperationType.DEPOSIT, new BigDecimal("1000.00"), key());

        runConcurrently(1_200, i -> {
            switch (i % 6) {
                case 0 -> transferService.transfer(a, hot, ONE, key());
                case 1 -> transferService.transfer(hot, a, ONE, key());
                case 2 -> transferService.transfer(b, hot, ONE, key());
                case 3 -> transferService.transfer(hot, b, ONE, key());
                case 4 -> walletService.apply(hot, OperationType.DEPOSIT, ONE, key());
                default -> {
                    Hold hold = holdService.authorize(hot, ONE, Duration.ofMinutes(5), key()).value();
                    holdService.capture(hold.id(), null);
                }
            }
        });

        // every pair of opposite transfers cancels out; deposits and captures were 200 each
        assertThat(walletService.get(a).balance()).isEqualByComparingTo("1000.00");
        assertThat(walletService.get(b).balance()).isEqualByComparingTo("1000.00");
        assertThat(walletService.get(hot).balance()).isEqualByComparingTo("1000.00");
        assertThat(walletService.get(hot).held()).isEqualByComparingTo("0.00");
        assertReconciled(reconciliation);
    }

    private BigDecimal mainRowBalance(UUID id) {
        return jdbc.sql("SELECT balance FROM wallets WHERE id = :id").param("id", id).query(BigDecimal.class).single();
    }

    private BigDecimal parked(UUID id) {
        return jdbc.sql("SELECT sum(amount) FROM wallet_credit_shards WHERE wallet_id = :id")
                .param("id", id).query(BigDecimal.class).single();
    }

    private MvcTestResult operation(String walletId, String type, String amount) {
        return mvc.post().uri("/api/v1/wallets/{id}/operations", walletId)
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\": \"%s\", \"amount\": %s}".formatted(type, amount))
                .exchange();
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static void runConcurrently(int requests, IntConsumer request) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(32)) {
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
