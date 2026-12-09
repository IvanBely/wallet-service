package io.github.ivanbely.wallet;

import io.github.ivanbely.wallet.domain.DailyLimitExceededException;
import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.Idempotent;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.Operation;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.ledger.Reconciliation;
import io.github.ivanbely.wallet.service.HoldService;
import io.github.ivanbely.wallet.service.TransferService;
import io.github.ivanbely.wallet.service.WalletService;
import com.jayway.jsonpath.JsonPath;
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
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Daily debit limit: what counts, what comes back, when it resets, and that parallel requests cannot overshoot. */
@SpringBootTest(properties = {"wallet.holds.expiry.enabled=false", "wallet.reconciliation.enabled=false"})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DailyLimitTest {

    private static final BigDecimal ONE = new BigDecimal("1.00");
    private static final Duration TTL = Duration.ofMinutes(10);

    @Autowired
    WalletService walletService;

    @Autowired
    TransferService transferService;

    @Autowired
    HoldService holdService;

    @Autowired
    Reconciliation reconciliation;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MockMvcTester mvc;

    @Test
    void withdrawalsOutgoingTransfersAndHoldsCountDepositsDoNot() {
        UUID walletId = walletWith("1000.00", "100.00");
        UUID other = walletService.create().id();

        withdraw(walletId, "40.00");
        transferService.transfer(walletId, other, money("30.00"), key());
        holdService.authorize(walletId, money("20.00"), TTL, key());
        walletService.apply(walletId, OperationType.DEPOSIT, money("500.00"), key());
        assertThat(walletService.get(walletId).debitedToday()).isEqualByComparingTo("90.00");

        assertThatThrownBy(() -> withdraw(walletId, "10.01")).isInstanceOf(DailyLimitExceededException.class);
        assertThatThrownBy(() -> transferService.transfer(walletId, other, money("10.01"), key()))
                .isInstanceOf(DailyLimitExceededException.class);
        assertThatThrownBy(() -> holdService.authorize(walletId, money("10.01"), TTL, key()))
                .isInstanceOf(DailyLimitExceededException.class);
        withdraw(walletId, "10.00");

        assertThat(walletService.get(walletId).dailyLimitRemaining()).isEqualByComparingTo("0.00");
        // incoming money is not limited, and the recipient of a transfer is not charged
        assertThat(walletService.get(other).debitedToday()).isEqualByComparingTo("0.00");
        assertReconciled(reconciliation);
    }

    @Test
    void unusedPartOfAHoldGoesBackToTheLimit() {
        UUID walletId = walletWith("1000.00", "100.00");

        Hold captured = holdService.authorize(walletId, money("60.00"), TTL, key()).value();
        assertThatThrownBy(() -> withdraw(walletId, "50.00")).isInstanceOf(DailyLimitExceededException.class);
        holdService.capture(captured.id(), money("45.00"));
        assertThat(walletService.get(walletId).debitedToday()).isEqualByComparingTo("45.00");

        Hold voided = holdService.authorize(walletId, money("30.00"), TTL, key()).value();
        holdService.voidHold(voided.id());
        Hold expired = holdService.authorize(walletId, money("20.00"), Duration.ofSeconds(1), key()).value();
        holdService.expireDue(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(1), 1_000);
        assertThat(holdService.get(expired.id()).status().name()).isEqualTo("EXPIRED");
        assertThat(walletService.get(walletId).debitedToday()).isEqualByComparingTo("45.00");

        withdraw(walletId, "55.00");
        assertThatThrownBy(() -> withdraw(walletId, "0.01")).isInstanceOf(DailyLimitExceededException.class);
        assertReconciled(reconciliation);
    }

    @Test
    void limitResetsTheNextDayAndYesterdaysHoldDoesNotRaiseIt() {
        UUID walletId = walletWith("1000.00", "100.00");
        withdraw(walletId, "100.00");
        assertThatThrownBy(() -> withdraw(walletId, "1.00")).isInstanceOf(DailyLimitExceededException.class);

        moveToYesterday(walletId);
        assertThat(walletService.get(walletId).debitedToday()).isEqualByComparingTo("0.00");
        withdraw(walletId, "100.00");

        // a hold counted against yesterday's limit and voided today gives nothing back to today
        UUID other = walletWith("1000.00", "100.00");
        Hold hold = holdService.authorize(other, money("50.00"), TTL, key()).value();
        moveToYesterday(other);
        jdbc.sql("UPDATE holds SET created_at = created_at - INTERVAL '1 day' WHERE id = :id")
                .param("id", hold.id()).update();
        withdraw(other, "80.00");
        holdService.voidHold(hold.id());
        assertThat(walletService.get(other).debitedToday()).isEqualByComparingTo("80.00");
        assertThatThrownBy(() -> withdraw(other, "30.00")).isInstanceOf(DailyLimitExceededException.class);
        assertReconciled(reconciliation);
    }

    @Test
    void missingFundsAreReportedBeforeTheLimit() {
        UUID poor = walletWith("10.00", "100.00");
        assertThatThrownBy(() -> withdraw(poor, "50.00")).isInstanceOf(InsufficientFundsException.class);

        UUID limited = walletWith("1000.00", "10.00");
        assertThatThrownBy(() -> withdraw(limited, "50.00")).isInstanceOf(DailyLimitExceededException.class);
    }

    @Test
    void retryOfASucceededWithdrawalIsReplayedEvenWhenTheLimitIsUsedUp() {
        UUID walletId = walletWith("1000.00", "100.00");
        String key = key();

        Idempotent<Operation> first = walletService.apply(walletId, OperationType.WITHDRAW, money("100.00"), key);
        Idempotent<Operation> retry = walletService.apply(walletId, OperationType.WITHDRAW, money("100.00"), key);

        assertThat(retry.replayed()).isTrue();
        assertThat(retry.value().id()).isEqualTo(first.value().id());
        assertThat(walletService.get(walletId).debitedToday()).isEqualByComparingTo("100.00");
    }

    @Test
    void parallelDebitsNeverExceedTheLimit() throws Exception {
        UUID walletId = walletWith("1000.00", "100.00");
        UUID other = walletService.create().id();
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();

        runConcurrently(900, i -> {
            try {
                switch (i % 3) {
                    case 0 -> withdraw(walletId, "1.00");
                    case 1 -> transferService.transfer(walletId, other, ONE, key());
                    default -> holdService.authorize(walletId, ONE, TTL, key());
                }
                succeeded.incrementAndGet();
            } catch (DailyLimitExceededException e) {
                limited.incrementAndGet();
            }
        });

        assertThat(succeeded).hasValue(100);
        assertThat(limited).hasValue(800);
        assertThat(walletService.get(walletId).debitedToday()).isEqualByComparingTo("100.00");
        assertThat(walletService.get(walletId).available()).isEqualByComparingTo("900.00");
        assertReconciled(reconciliation);
    }

    @Test
    void parallelDebitsOnAShardedWalletNeverExceedTheLimit() throws Exception {
        UUID walletId = walletService.create(8, money("50.00")).id();
        for (int i = 0; i < 10; i++) {
            walletService.apply(walletId, OperationType.DEPOSIT, money("100.00"), key());
        }
        AtomicInteger succeeded = new AtomicInteger();

        runConcurrently(500, i -> {
            try {
                withdraw(walletId, "1.00");
                succeeded.incrementAndGet();
            } catch (DailyLimitExceededException ignored) {
                // expected after 50
            }
        });

        assertThat(succeeded).hasValue(50);
        assertThat(walletService.get(walletId).balance()).isEqualByComparingTo("950.00");
        assertReconciled(reconciliation);
    }

    @Test
    void limitIsSetAtCreationChangedAndRemovedOverHttp() throws Exception {
        MvcTestResult created = mvc.post().uri("/api/v1/wallets")
                .contentType(MediaType.APPLICATION_JSON).content("{\"dailyLimit\": 100.00}").exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED).bodyJson().extractingPath("$.dailyLimit").isEqualTo(100.0);
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        assertThat(operation(id, "DEPOSIT", "500.00")).hasStatus(HttpStatus.CREATED);
        assertThat(operation(id, "WITHDRAW", "70.00")).hasStatus(HttpStatus.CREATED);

        assertThat(mvc.get().uri("/api/v1/wallets/{id}", id)).bodyJson().satisfies(json -> {
            assertThat(json).extractingPath("$.debitedToday").isEqualTo(70.0);
            assertThat(json).extractingPath("$.dailyLimitRemaining").isEqualTo(30.0);
        });
        assertThat(operation(id, "WITHDRAW", "40.00")).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.code").isEqualTo("daily-limit-exceeded");

        assertThat(setLimit(id, "{\"dailyLimit\": 200.00}")).hasStatus(HttpStatus.OK)
                .bodyJson().extractingPath("$.dailyLimitRemaining").isEqualTo(130.0);
        assertThat(operation(id, "WITHDRAW", "40.00")).hasStatus(HttpStatus.CREATED);

        assertThat(setLimit(id, "{\"dailyLimit\": null}")).hasStatus(HttpStatus.OK)
                .bodyJson().extractingPath("$.dailyLimit").isNull();
        assertThat(operation(id, "WITHDRAW", "300.00")).hasStatus(HttpStatus.CREATED);

        assertThat(setLimit(id, "{\"dailyLimit\": -5}")).hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.code").isEqualTo("validation-failed");
        assertThat(setLimit(UUID.randomUUID().toString(), "{\"dailyLimit\": 10}")).hasStatus(HttpStatus.NOT_FOUND);
    }

    private UUID walletWith(String balance, String dailyLimit) {
        UUID walletId = walletService.create(0, money(dailyLimit)).id();
        walletService.apply(walletId, OperationType.DEPOSIT, money(balance), key());
        return walletId;
    }

    private void withdraw(UUID walletId, String amount) {
        walletService.apply(walletId, OperationType.WITHDRAW, money(amount), key());
    }

    /** As if everything debited so far had happened yesterday (the limit's day is UTC in tests too). */
    private void moveToYesterday(UUID walletId) {
        jdbc.sql("UPDATE wallets SET debited_day = :yesterday WHERE id = :id")
                .param("yesterday", LocalDate.now(ZoneOffset.UTC).minusDays(1))
                .param("id", walletId)
                .update();
    }

    private MvcTestResult operation(String walletId, String type, String amount) {
        return mvc.post().uri("/api/v1/wallets/{id}/operations", walletId)
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\": \"%s\", \"amount\": %s}".formatted(type, amount))
                .exchange();
    }

    private MvcTestResult setLimit(String walletId, String body) {
        return mvc.put().uri("/api/v1/wallets/{id}/daily-limit", walletId)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static BigDecimal money(String amount) {
        return new BigDecimal(amount);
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
