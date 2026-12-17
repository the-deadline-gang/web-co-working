package com.cosync.booking.client;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.WalletUnavailableException;

@Component 
public class WalletClient {
    private static final Logger log = LoggerFactory.getLogger(WalletClient.class);

    private final RestClient wallet;

    @Autowired
    public WalletClient(@Value("${app.wallet.url}") String baseUrl,
                          @Value("${app.internal.token}") String internalToken) {
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(Duration.ofSeconds(2));
        timeouts.setReadTimeout(Duration.ofSeconds(3));
        this.wallet = RestClient.builder()
            .baseUrl(baseUrl)
            .requestFactory(timeouts)
            .defaultHeader("X-Internal-Token", internalToken)
            .build();
    }
    // ไว้ให้ test ส่ง builder ที่ผูกกับ MockRestServiceServer เข้ามา
    WalletClient(RestClient.Builder builder, String baseUrl, String internalToken) {
        this.wallet = builder.baseUrl(baseUrl)
                            .defaultHeader("X-Internal-Token", internalToken)
                            .build();
    }

    /** ตัดเงินค่าจอง ใช้ key เดิมเสมอ กดซ้ำหรือ retry จะไม่ตัดซ้ำ */
    public void debit(Long userId, BigDecimal amount, Long bookingId, String note) {
        String key = "booking-" + bookingId + "-pay";
        try {
            wallet.post()
                  .uri("/internal/wallets/{userId}/debit", userId)
                  .header("Idempotency-Key", key)
                  .body(new MoneyMoveRequest(amount, "BOOKING", "BOOKING", bookingId, note))
                  .retrieve()
                  .toBodilessEntity();
            log.info("wallet debit ok bookingId={} key={}", bookingId, key);   // ไว้ไล่ตอน BQ2
        } catch (HttpClientErrorException.UnprocessableContent e) {             // 422 ต้องมาก่อน
            WalletError err = e.getResponseBodyAs(WalletError.class);
            Map<String, String> details = Map.of();
            if (err != null && err.details() != null) {
                details = err.details();
            }  throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "INSUFFICIENT_BALANCE", "ยอดเงินไม่เพียงพอ", details);
        } catch (RestClientException e) {                                      // ที่เหลือทั้งหมด
            log.error("wallet debit failed bookingId={} key={}", bookingId, key, e);
            throw new WalletUnavailableException();
        }
    }

    public void credit(Long userId, BigDecimal amount, Long bookingId, String note) {
        String key = "booking-" + bookingId + "-refund";
        try {
            wallet.post()
                  .uri("/internal/wallets/{userId}/credit", userId)
                  .header("Idempotency-Key", key)
                  .body(new MoneyMoveRequest(amount, "REFUND", "BOOKING", bookingId, note))
                  .retrieve()
                  .toBodilessEntity();
            log.info("wallet credit ok bookingId={} key={}", bookingId, key);   
        } catch (RestClientException e) {                                      // ที่เหลือทั้งหมด
            log.error("wallet credit failed bookingId={} key={}", bookingId, key, e);
            throw new WalletUnavailableException();
        }
    }


    private record MoneyMoveRequest(BigDecimal amount, String type, String refType, Long refId, String note) {}

    private record WalletError(String code, String message, Map<String, String> details) {}

    

}
