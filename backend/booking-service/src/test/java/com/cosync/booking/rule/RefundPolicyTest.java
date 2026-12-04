package com.cosync.booking.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** ตาราง 2.3: ก่อนเริ่ม ≥ full ชม. คืน 100% · ≥ half ชม. คืน 50% · น้อยกว่านั้น 0% · เงินคืนปัดลง (BQ3) */
class RefundPolicyTest {

    private static final int FULL = 24;   // ค่าตาม seed V2
    private static final int HALF = 2;

    @ParameterizedTest(name = "{0} วินาทีก่อนเริ่ม → {1}%")
    @CsvSource({
            "172800, 100",   // 48 ชม.
            "86400,  100",   // 24.00 ชม. พอดี (ขอบ ≥)
            "86399,  50",    // 23:59:59
            "86364,  50",    // 23.99 ชม. ตามแผนทดสอบ
            "7200,   50",    // 2.00 ชม. พอดี (ขอบ ≥)
            "7199,   0",     // 1:59:59
            "7164,   0",     // 1.99 ชม. ตามแผนทดสอบ
            "0,      0",     // ถึงเวลาเริ่มพอดี
            "-60,    0"      // เลยเวลาเริ่มไปแล้ว (คืน 0 ไม่ได้แปลว่ายกเลิกได้ service ต้องตอบ 409 เอง)
    })
    @DisplayName("TC-RFP-01 เปอร์เซ็นต์ตามเวลาที่เหลือ (เกณฑ์ 24 / 2)")
    void percentFor(long seconds, int expected) {
        assertThat(RefundPolicy.percentFor(Duration.ofSeconds(seconds), FULL, HALF)).isEqualTo(expected);
    }

    @Test
    @DisplayName("TC-RFP-02 เกณฑ์มาจากค่าตั้ง ไม่ได้ตายตัว: เปลี่ยนเป็น 48 / 6 แล้ว 24 ชม. ได้แค่ 50%")
    void thresholdsFromSettings() {
        assertThat(RefundPolicy.percentFor(Duration.ofHours(24), 48, 6)).isEqualTo(50);
        assertThat(RefundPolicy.percentFor(Duration.ofHours(48), 48, 6)).isEqualTo(100);
        assertThat(RefundPolicy.percentFor(Duration.ofHours(5), 48, 6)).isZero();
    }

    @Test
    @DisplayName("TC-RFP-03 ใช้กับ Duration.between(now, startAt) จริง: จองเริ่ม 14:00 ยกเลิก 12:00:01 → 0%")
    void withRealInstants() {
        Instant start = Instant.parse("2026-12-01T07:00:00Z");     // 14:00 เวลาไทย
        Instant now = Instant.parse("2026-12-01T05:00:01Z");       // 12:00:01 เหลือ 1:59:59

        assertThat(RefundPolicy.percentFor(Duration.between(now, start), FULL, HALF)).isZero();
    }

    @ParameterizedTest(name = "{0} × {1}% = {2}")
    @CsvSource({
            "240.00, 100, 240.00",
            "240.00, 50,  120.00",   // TC-06 ในแผนทดสอบ
            "240.00, 0,   0.00",
            "80.01,  50,  40.00",    // 40.005 → ปัดลง
            "0.01,   50,  0.00"
    })
    @DisplayName("TC-RFP-04 จำนวนเงินคืน ทศนิยม 2 ตำแหน่ง ปัดลง")
    void refundAmount(String price, int percent, String expected) {
        BigDecimal r = RefundPolicy.refundAmount(new BigDecimal(price), percent);

        assertThat(r).isEqualByComparingTo(expected);
        assertThat(r.scale()).isEqualTo(2);
    }
}
