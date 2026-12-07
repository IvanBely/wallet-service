package io.github.ivanbely.wallet;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WalletApiTest {

    @Autowired
    MockMvcTester mvc;

    @Test
    void createsWalletWithZeroBalance() {
        MvcTestResult result = mvc.post().uri("/api/v1/wallets").exchange();

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).headers().containsHeader("Location");
        assertThat(result).bodyJson().extractingPath("$.balance").isEqualTo(0.0);
    }

    @Test
    void depositThenWithdrawUpdatesBalance() {
        String walletId = createWallet();

        assertThat(operation(walletId, "DEPOSIT", "100.50")).hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.balanceAfter").isEqualTo(100.5);
        assertThat(operation(walletId, "WITHDRAW", "40.25")).hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.balanceAfter").isEqualTo(60.25);

        assertThat(balance(walletId)).isEqualTo(60.25);
    }

    @Test
    void rejectsWithdrawalAboveBalance() {
        String walletId = createWallet();
        operation(walletId, "DEPOSIT", "10.00");

        MvcTestResult result = operation(walletId, "WITHDRAW", "10.01");

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("insufficient-funds");
        assertThat(balance(walletId)).isEqualTo(10.0);
    }

    @Test
    void unknownWalletIsNotFound() {
        String unknown = UUID.randomUUID().toString();

        assertThat(mvc.get().uri("/api/v1/wallets/{id}", unknown))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.code").isEqualTo("wallet-not-found");
        assertThat(operation(unknown, "DEPOSIT", "1.00")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(operation(unknown, "WITHDRAW", "1.00")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/api/v1/wallets/{id}/operations", unknown)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void validatesAmount() {
        String walletId = createWallet();

        for (String amount : new String[]{"0", "-5.00", "1.001"}) {
            MvcTestResult result = operation(walletId, "DEPOSIT", amount);
            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("validation-failed");
            assertThat(result).bodyJson().extractingPath("$.errors.amount").isNotNull();
        }
    }

    @Test
    void rejectsUnknownAndTransferOperationTypes() {
        String walletId = createWallet();

        assertThat(operation(walletId, "STEAL", "1.00")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(operation(walletId, "TRANSFER_IN", "1.00")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void requiresIdempotencyKey() {
        String walletId = createWallet();

        assertThat(mvc.post().uri("/api/v1/wallets/{id}/operations", walletId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\": \"DEPOSIT\", \"amount\": 1.00}"))
                .hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void retryWithSameKeyIsAppliedOnce() {
        String walletId = createWallet();
        String key = UUID.randomUUID().toString();

        MvcTestResult first = operation(walletId, "DEPOSIT", "25.00", key);
        MvcTestResult retry = operation(walletId, "DEPOSIT", "25.00", key);

        assertThat(first).hasStatus(HttpStatus.CREATED);
        assertThat(retry).hasStatus(HttpStatus.OK);
        assertThat(retry).headers().hasValue("Idempotent-Replayed", "true");
        assertThat(id(retry)).isEqualTo(id(first));
        assertThat(balance(walletId)).isEqualTo(25.0);
    }

    @Test
    void retryOfSucceededWithdrawalIsReplayedEvenWhenFundsAreGone() {
        String walletId = createWallet();
        operation(walletId, "DEPOSIT", "100.00");
        String key = UUID.randomUUID().toString();

        assertThat(operation(walletId, "WITHDRAW", "60.00", key)).hasStatus(HttpStatus.CREATED);
        assertThat(operation(walletId, "WITHDRAW", "60.00", key)).hasStatus(HttpStatus.OK)
                .headers().hasValue("Idempotent-Replayed", "true");
        assertThat(balance(walletId)).isEqualTo(40.0);
    }

    @Test
    void sameKeyForDifferentRequestIsRejected() {
        String walletId = createWallet();
        String key = UUID.randomUUID().toString();
        operation(walletId, "DEPOSIT", "25.00", key);

        MvcTestResult result = operation(walletId, "DEPOSIT", "30.00", key);

        assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("idempotency-key-reused");
        assertThat(balance(walletId)).isEqualTo(25.0);
    }

    @Test
    void transfersMoneyBetweenWallets() {
        String from = createWallet();
        String to = createWallet();
        operation(from, "DEPOSIT", "100.00");

        MvcTestResult result = transfer(from, to, "30.00", UUID.randomUUID().toString());

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(balance(from)).isEqualTo(70.0);
        assertThat(balance(to)).isEqualTo(30.0);
        assertThat(mvc.get().uri("/api/v1/wallets/{id}/operations", to))
                .bodyJson().extractingPath("$.items[0].type").isEqualTo("TRANSFER_IN");
    }

    @Test
    void rejectsInvalidTransfers() {
        String from = createWallet();
        String to = createWallet();
        operation(from, "DEPOSIT", "10.00");

        assertThat(transfer(from, to, "10.01", UUID.randomUUID().toString()))
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.code").isEqualTo("insufficient-funds");
        assertThat(transfer(from, from, "1.00", UUID.randomUUID().toString()))
                .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyJson().extractingPath("$.code").isEqualTo("same-wallet-transfer");
        assertThat(transfer(from, UUID.randomUUID().toString(), "1.00", UUID.randomUUID().toString()))
                .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(balance(from)).isEqualTo(10.0);
        assertThat(balance(to)).isEqualTo(0.0);
    }

    @Test
    void historyIsPagedNewestFirst() {
        String walletId = createWallet();
        for (int i = 1; i <= 5; i++) {
            operation(walletId, "DEPOSIT", i + ".00");
        }

        List<Double> amounts = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var request = mvc.get().uri("/api/v1/wallets/{id}/operations", walletId).param("limit", "2");
            if (cursor != null) {
                request = request.param("cursor", cursor);
            }
            String body = contentOf(request.exchange());
            amounts.addAll(JsonPath.<List<Double>>read(body, "$.items[*].amount"));
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(amounts).containsExactly(5.0, 4.0, 3.0, 2.0, 1.0);
    }

    @Test
    void rejectsMalformedCursorAndLimit() {
        String walletId = createWallet();

        assertThat(mvc.get().uri("/api/v1/wallets/{id}/operations", walletId).param("cursor", "garbage"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.code").isEqualTo("invalid-cursor");
        assertThat(mvc.get().uri("/api/v1/wallets/{id}/operations", walletId).param("limit", "500"))
                .hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void publishesOpenApiDescription() {
        assertThat(mvc.get().uri("/v3/api-docs"))
                .hasStatusOk()
                .bodyJson().extractingPath("$.paths['/api/v1/transfers']").isNotNull();
    }

    private String createWallet() {
        return id(mvc.post().uri("/api/v1/wallets").exchange());
    }

    private double balance(String walletId) {
        return ((Number) JsonPath.read(contentOf(mvc.get().uri("/api/v1/wallets/{id}", walletId).exchange()),
                "$.balance")).doubleValue();
    }

    private MvcTestResult operation(String walletId, String type, String amount) {
        return operation(walletId, type, amount, UUID.randomUUID().toString());
    }

    private MvcTestResult operation(String walletId, String type, String amount, String key) {
        return mvc.post().uri("/api/v1/wallets/{id}/operations", walletId)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\": \"%s\", \"amount\": %s}".formatted(type, amount))
                .exchange();
    }

    private MvcTestResult transfer(String from, String to, String amount, String key) {
        return mvc.post().uri("/api/v1/transfers")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromWalletId\": \"%s\", \"toWalletId\": \"%s\", \"amount\": %s}"
                        .formatted(from, to, amount))
                .exchange();
    }

    private static String id(MvcTestResult result) {
        return JsonPath.read(contentOf(result), "$.id");
    }

    private static String contentOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
