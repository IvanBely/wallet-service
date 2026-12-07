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

        assertThat(mvc.get().uri("/api/v1/wallets/{id}", walletId))
                .hasStatusOk()
                .bodyJson().extractingPath("$.balance").isEqualTo(60.25);
    }

    @Test
    void rejectsWithdrawalAboveBalance() {
        String walletId = createWallet();
        operation(walletId, "DEPOSIT", "10.00");

        MvcTestResult result = operation(walletId, "WITHDRAW", "10.01");

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("insufficient-funds");
        assertThat(mvc.get().uri("/api/v1/wallets/{id}", walletId))
                .bodyJson().extractingPath("$.balance").isEqualTo(10.0);
    }

    @Test
    void unknownWalletIsNotFound() {
        UUID unknown = UUID.randomUUID();

        assertThat(mvc.get().uri("/api/v1/wallets/{id}", unknown))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.code").isEqualTo("wallet-not-found");
        assertThat(operation(unknown.toString(), "DEPOSIT", "1.00")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(operation(unknown.toString(), "WITHDRAW", "1.00")).hasStatus(HttpStatus.NOT_FOUND);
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
    void rejectsUnknownOperationType() {
        String walletId = createWallet();

        assertThat(operation(walletId, "STEAL", "1.00")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    private String createWallet() {
        MvcTestResult result = mvc.post().uri("/api/v1/wallets").exchange();
        return JsonPath.read(contentOf(result), "$.id");
    }

    private MvcTestResult operation(String walletId, String type, String amount) {
        return mvc.post().uri("/api/v1/wallets/{id}/operations", walletId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"type": "%s", "amount": %s}
                        """.formatted(type, amount))
                .exchange();
    }

    private static String contentOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
