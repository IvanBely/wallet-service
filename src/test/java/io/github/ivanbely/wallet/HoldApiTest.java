package io.github.ivanbely.wallet;

import com.jayway.jsonpath.JsonPath;
import io.github.ivanbely.wallet.service.HoldService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "wallet.holds.expiry.enabled=false")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class HoldApiTest {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    HoldService holdService;

    @Test
    void heldMoneyIsNotAvailable() {
        String walletId = walletWith("100.00");

        assertThat(authorize(walletId, "30.00", key())).hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.status").isEqualTo("ACTIVE");

        assertThat(wallet(walletId, "$.balance")).isEqualTo(100.0);
        assertThat(wallet(walletId, "$.held")).isEqualTo(30.0);
        assertThat(wallet(walletId, "$.available")).isEqualTo(70.0);
        assertThat(operation(walletId, "WITHDRAW", "70.01")).hasStatus(HttpStatus.CONFLICT);
        assertThat(operation(walletId, "WITHDRAW", "70.00")).hasStatus(HttpStatus.CREATED);
    }

    @Test
    void captureTakesTheMoneyOnce() {
        String walletId = walletWith("100.00");
        String holdId = id(authorize(walletId, "30.00", key()));

        MvcTestResult capture = mvc.post().uri("/api/v1/holds/{id}/capture", holdId).exchange();

        assertThat(capture).hasStatusOk();
        assertThat(capture).bodyJson().extractingPath("$.status").isEqualTo("CAPTURED");
        assertThat(capture).bodyJson().extractingPath("$.capturedAmount").isEqualTo(30.0);
        assertThat(wallet(walletId, "$.balance")).isEqualTo(70.0);
        assertThat(wallet(walletId, "$.held")).isEqualTo(0.0);
        assertThat(mvc.get().uri("/api/v1/wallets/{id}/operations", walletId))
                .bodyJson().extractingPath("$.items[0].type").isEqualTo("CAPTURE");

        assertThat(mvc.post().uri("/api/v1/holds/{id}/capture", holdId))
                .hasStatusOk()
                .headers().hasValue("Idempotent-Replayed", "true");
        assertThat(wallet(walletId, "$.balance")).isEqualTo(70.0);
        assertThat(mvc.post().uri("/api/v1/holds/{id}/void", holdId))
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.code").isEqualTo("hold-not-active");
    }

    @Test
    void partialCaptureReleasesTheRest() {
        String walletId = walletWith("100.00");
        String holdId = id(authorize(walletId, "50.00", key()));

        assertThat(capture(holdId, "60.00")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyJson().extractingPath("$.code").isEqualTo("capture-exceeds-hold");
        assertThat(capture(holdId, "20.00")).hasStatusOk();

        assertThat(wallet(walletId, "$.balance")).isEqualTo(80.0);
        assertThat(wallet(walletId, "$.available")).isEqualTo(80.0);
        assertThat(capture(holdId, "25.00")).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void voidReleasesTheReservation() {
        String walletId = walletWith("100.00");
        String holdId = id(authorize(walletId, "40.00", key()));

        assertThat(mvc.post().uri("/api/v1/holds/{id}/void", holdId))
                .hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("VOIDED");
        assertThat(wallet(walletId, "$.available")).isEqualTo(100.0);

        assertThat(mvc.post().uri("/api/v1/holds/{id}/void", holdId))
                .hasStatusOk()
                .headers().hasValue("Idempotent-Replayed", "true");
        assertThat(mvc.post().uri("/api/v1/holds/{id}/capture", holdId)).hasStatus(HttpStatus.CONFLICT);
        assertThat(wallet(walletId, "$.balance")).isEqualTo(100.0);
    }

    @Test
    void authorizeIsIdempotentAndChecksFunds() {
        String walletId = walletWith("10.00");
        String key = key();

        MvcTestResult first = authorize(walletId, "6.00", key);
        MvcTestResult retry = authorize(walletId, "6.00", key);

        assertThat(retry).hasStatus(HttpStatus.OK).headers().hasValue("Idempotent-Replayed", "true");
        assertThat(id(retry)).isEqualTo(id(first));
        assertThat(wallet(walletId, "$.held")).isEqualTo(6.0);
        assertThat(authorize(walletId, "7.00", key())).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.code").isEqualTo("insufficient-funds");
        assertThat(authorize(walletId, "1.00", key)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(authorize(UUID.randomUUID().toString(), "1.00", key())).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/api/v1/holds/{id}", UUID.randomUUID()))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.code").isEqualTo("hold-not-found");
    }

    @Test
    void expiredHoldIsReleasedAndCannotBeCaptured() {
        String walletId = walletWith("100.00");
        String holdId = id(mvc.post().uri("/api/v1/wallets/{id}/holds", walletId)
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 25.00, \"ttlSeconds\": 60}")
                .exchange());

        assertThat(holdService.expireDue(OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(30), 100)).isZero();
        int expired = holdService.expireDue(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(2), 1000);

        assertThat(expired).isGreaterThanOrEqualTo(1);
        assertThat(mvc.get().uri("/api/v1/holds/{id}", holdId))
                .bodyJson().extractingPath("$.status").isEqualTo("EXPIRED");
        assertThat(wallet(walletId, "$.available")).isEqualTo(100.0);
        assertThat(mvc.post().uri("/api/v1/holds/{id}/capture", holdId)).hasStatus(HttpStatus.CONFLICT);
    }

    private String walletWith(String amount) {
        String walletId = id(mvc.post().uri("/api/v1/wallets").exchange());
        operation(walletId, "DEPOSIT", amount);
        return walletId;
    }

    private MvcTestResult authorize(String walletId, String amount, String key) {
        return mvc.post().uri("/api/v1/wallets/{id}/holds", walletId)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": %s}".formatted(amount))
                .exchange();
    }

    private MvcTestResult capture(String holdId, String amount) {
        return mvc.post().uri("/api/v1/holds/{id}/capture", holdId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": %s}".formatted(amount))
                .exchange();
    }

    private MvcTestResult operation(String walletId, String type, String amount) {
        return mvc.post().uri("/api/v1/wallets/{id}/operations", walletId)
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\": \"%s\", \"amount\": %s}".formatted(type, amount))
                .exchange();
    }

    private double wallet(String walletId, String path) {
        return ((Number) JsonPath.read(contentOf(mvc.get().uri("/api/v1/wallets/{id}", walletId).exchange()),
                path)).doubleValue();
    }

    private static String key() {
        return UUID.randomUUID().toString();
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
