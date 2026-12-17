package com.cosync.booking.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.WalletUnavailableException;

/**
 * WalletClient.debit ↔ wallet-service (จำลองด้วย MockRestServiceServer ไม่ยิงเครือข่ายจริง)
 * 200 → ผ่าน · 422 → ApiException INSUFFICIENT_BALANCE พร้อม details · อย่างอื่นทั้งหมด → WalletUnavailableException (503)
 * ส่ง X-Internal-Token และ Idempotency-Key = booking-{id}-pay ทุกครั้ง
 */
class WalletClientTest {

    private static final String URL = "http://wallet.test/internal/wallets/12/debit";
    private static final String CREDIT_URL = "http://wallet.test/internal/wallets/12/credit";
    private static final String TOKEN = "test-internal-token";
    private static final String OK_BODY = """
            {"txnId": "T-1", "type": "BOOKING", "amount": 240.00, "balanceAfter": 760.00}
            """;
    private static final String ERROR_422 = """
            {"code": "INSUFFICIENT_BALANCE", "message": "ยอดเงินไม่พอ",
             "details": {"balance": "50.00", "shortfall": "190.00"}}
            """;

    MockRestServiceServer server;
    WalletClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new WalletClient(builder, "http://wallet.test", TOKEN);
    }

    private void debit() {
        client.debit(12L, new BigDecimal("240.00"), 192L, "B-ROOM-01 14:00-16:00");
    }

    @Test
    @DisplayName("TC-BKW-01 wallet ตอบ 200 → ผ่านไม่มี exception · เรียก POST path ถูกครั้งเดียว")
    void ok() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(OK_BODY, MediaType.APPLICATION_JSON));

        assertThatCode(this::debit).doesNotThrowAnyException();
        server.verify();
    }

    @Test
    @DisplayName("TC-BKW-02 ส่ง X-Internal-Token และ Idempotency-Key = booking-192-pay")
    void sendsHeaders() {
        server.expect(requestTo(URL))
                .andExpect(header("X-Internal-Token", TOKEN))
                .andExpect(header("Idempotency-Key", "booking-192-pay"))
                .andRespond(withSuccess(OK_BODY, MediaType.APPLICATION_JSON));

        debit();
        server.verify();
    }

    @Test
    @DisplayName("TC-BKW-03 body ที่ส่ง: amount · type=BOOKING · refType=BOOKING · refId · note")
    void sendsBody() {
        server.expect(requestTo(URL))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"amount": 240.00, "type": "BOOKING", "refType": "BOOKING",
                         "refId": 192, "note": "B-ROOM-01 14:00-16:00"}
                        """))
                .andRespond(withSuccess(OK_BODY, MediaType.APPLICATION_JSON));

        debit();
        server.verify();
    }

    @Test
    @DisplayName("TC-BKW-04 เรียกซ้ำ (retry) → Idempotency-Key เดิมทุกครั้ง ไม่สุ่มใหม่ (กันตัดซ้ำ)")
    void keyIsStableAcrossCalls() {
        server.expect(ExpectedCount.twice(), requestTo(URL))
                .andExpect(header("Idempotency-Key", "booking-192-pay"))
                .andRespond(withSuccess(OK_BODY, MediaType.APPLICATION_JSON));

        debit();
        debit();
        server.verify();
    }

    @Test
    @DisplayName("TC-BKW-05 wallet ตอบ 422 → ApiException 422 INSUFFICIENT_BALANCE · ส่ง balance/shortfall ต่อ")
    void insufficientBalance() {
        server.expect(requestTo(URL)).andRespond(
                withStatus(HttpStatusCode.valueOf(422)).contentType(MediaType.APPLICATION_JSON).body(ERROR_422));

        assertThatThrownBy(this::debit).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus().value()).isEqualTo(422);
            assertThat(e.getCode()).isEqualTo("INSUFFICIENT_BALANCE");
            assertThat(e.getDetails()).containsEntry("balance", "50.00").containsEntry("shortfall", "190.00");
        });
    }

    @Test
    @DisplayName("TC-BKW-06 422 ที่ไม่มี details มา → details เป็น map ว่าง (ไม่ใช่ null · ไม่ NPE)")
    void insufficientBalance_noDetails() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatusCode.valueOf(422))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\": \"INSUFFICIENT_BALANCE\", \"message\": \"x\"}"));

        assertThatThrownBy(this::debit).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getCode()).isEqualTo("INSUFFICIENT_BALANCE");
            assertThat(e.getDetails()).isNotNull().isEmpty();
        });
    }

    @Test
    @DisplayName("TC-BKW-07 422 ที่ไม่มี body เลย → ยังได้ INSUFFICIENT_BALANCE (details ว่าง)")
    void insufficientBalance_emptyBody() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatusCode.valueOf(422)));

        assertThatThrownBy(this::debit).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getCode()).isEqualTo("INSUFFICIENT_BALANCE");
            assertThat(e.getDetails()).isNotNull().isEmpty();
        });
    }

    @ParameterizedTest(name = "TC-BKW-08 wallet ตอบ {0} → WalletUnavailableException (503) ไม่ใช่ error ของผู้ใช้")
    @ValueSource(ints = {400, 401, 404, 409, 500, 502, 503})
    void otherStatusesBecomeUnavailable(int code) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatusCode.valueOf(code))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\": \"SOMETHING\", \"message\": \"x\"}"));

        assertThatThrownBy(this::debit).isInstanceOf(WalletUnavailableException.class);
    }

    @Test
    @DisplayName("TC-BKW-09 ต่อ wallet ไม่ได้ / timeout (IOException) → WalletUnavailableException")
    void connectionFailure() {
        server.expect(requestTo(URL)).andRespond(request -> {
            throw new IOException("timeout");
        });

        assertThatThrownBy(this::debit).isInstanceOf(WalletUnavailableException.class);
    }

    @Test
    @DisplayName("TC-BKW-10 422 ต้องไม่ถูกแปลงเป็น 503 (ลำดับ catch ถูก)")
    void unprocessableIsNotUnavailable() {
        server.expect(requestTo(URL)).andRespond(
                withStatus(HttpStatusCode.valueOf(422)).contentType(MediaType.APPLICATION_JSON).body(ERROR_422));

        assertThatThrownBy(this::debit)
                .isInstanceOf(ApiException.class)
                .isNotInstanceOf(WalletUnavailableException.class)
                .extracting(e -> ((ApiException) e).getStatus())
                .isNotEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    // ---------------------------------------------------------------- credit (คืนเงินตอนยกเลิก)

    private void credit() {
        client.credit(12L, new BigDecimal("120.00"), 192L, "B-ROOM-01 14:00-16:00");
    }

    @Test
    @DisplayName("TC-BKW-20 credit: wallet ตอบ 200 → ผ่าน · POST /credit · header ครบ (X-Internal-Token, Idempotency-Key = booking-192-refund)")
    void credit_ok() {
        server.expect(requestTo(CREDIT_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Token", TOKEN))
                .andExpect(header("Idempotency-Key", "booking-192-refund"))
                .andRespond(withSuccess(OK_BODY, MediaType.APPLICATION_JSON));

        assertThatCode(this::credit).doesNotThrowAnyException();
        server.verify();
    }

    @Test
    @DisplayName("TC-BKW-21 credit: body = amount · type=REFUND (ไม่ใช่ BOOKING) · refType=BOOKING · refId · note")
    void credit_body() {
        server.expect(requestTo(CREDIT_URL))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"amount": 120.00, "type": "REFUND", "refType": "BOOKING",
                         "refId": 192, "note": "B-ROOM-01 14:00-16:00"}
                        """))
                .andRespond(withSuccess(OK_BODY, MediaType.APPLICATION_JSON));

        credit();
        server.verify();
    }

    @Test
    @DisplayName("TC-BKW-22 credit: key ของคืนเงินไม่ซ้ำกับของจ่าย (booking-192-pay) และคงที่ทุกครั้งที่เรียกซ้ำ")
    void credit_keyStableAndDifferentFromPay() {
        server.expect(ExpectedCount.twice(), requestTo(CREDIT_URL))
                .andExpect(header("Idempotency-Key", "booking-192-refund"))
                .andRespond(withSuccess(OK_BODY, MediaType.APPLICATION_JSON));

        credit();
        credit();
        server.verify();
    }

    @ParameterizedTest(name = "TC-BKW-23 credit: wallet ตอบ {0} → WalletUnavailableException (503)")
    @ValueSource(ints = {400, 401, 404, 409, 422, 500, 503})
    void credit_anyFailureIsUnavailable(int code) {
        server.expect(requestTo(CREDIT_URL)).andRespond(withStatus(HttpStatusCode.valueOf(code))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\": \"SOMETHING\", \"message\": \"x\"}"));

        assertThatThrownBy(this::credit).isInstanceOf(WalletUnavailableException.class);
    }

    @Test
    @DisplayName("TC-BKW-24 credit: ต่อ wallet ไม่ได้ / timeout → WalletUnavailableException")
    void credit_connectionFailure() {
        server.expect(requestTo(CREDIT_URL)).andRespond(request -> {
            throw new IOException("timeout");
        });

        assertThatThrownBy(this::credit).isInstanceOf(WalletUnavailableException.class);
    }
}
