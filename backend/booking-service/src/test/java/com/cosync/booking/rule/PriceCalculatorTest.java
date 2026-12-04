package com.cosync.booking.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** BR-13: ราคา = rate × units × (100 − ส่วนลด) ÷ 100 · ทศนิยม 2 ตำแหน่ง ปัดลง (BQ3) */
class PriceCalculatorTest {

    private static BigDecimal price(String rate, int units, String discount) {
        return PriceCalculator.calculate(new BigDecimal(rate), units, new BigDecimal(discount));
    }

    @ParameterizedTest(name = "{0} × {1} ลด {2}% = {3}")
    @CsvSource({
            "120,    2, 10,    216.00",    // ตัวอย่างใน plan
            "250,    1, 0,     250.00",    // Day Pass ไม่มีส่วนลด (หารด้วย 0 ถ้าสูตรผิด)
            "40,     8, 0,     320.00",    // โต๊ะ 8 ชม.
            "120,    1, 33.33, 80.00",     // 80.004 → ปัดลง
            "99.99,  3, 15,    254.97",    // 254.9745 → ปัดลง
            "120,    1, 12.5,  105.00",    // ส่วนลดทศนิยม 1 ตำแหน่ง ลงตัว
            "300,    3, 100,   0.00",      // ฟรี
            "0.01,   1, 50,    0.00"       // 0.005 → ปัดลงเป็น 0.00
    })
    @DisplayName("TC-PRC-01 สูตรราคา")
    void formula(String rate, int units, String discount, String expected) {
        assertThat(price(rate, units, discount)).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("TC-PRC-02 ผลมีทศนิยม 2 ตำแหน่งเสมอ (หน้าจอ / wallet ได้รูปเดียวกัน)")
    void alwaysScaleTwo() {
        assertThat(price("120", 2, "0").scale()).isEqualTo(2);
        assertThat(price("120", 1, "33.33").scale()).isEqualTo(2);
        assertThat(price("300", 3, "100").scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("TC-PRC-03 ปัดลงไม่ใช่ปัดครึ่งขึ้น: 80.009 → 80.00 (HALF_UP จะได้ 80.01)")
    void roundsDownNotHalfUp() {
        // 80.009 × 1 × 100 / 100 = 80.009 → DOWN = 80.00 · HALF_UP = 80.01
        assertThat(price("80.009", 1, "0")).isEqualByComparingTo("80.00");
        // 33.33 × 3 × 95 / 100 = 94.9905 → DOWN = 94.99 · HALF_UP = 94.99 · UP = 95.00
        assertThat(price("33.33", 3, "5")).isEqualByComparingTo("94.99");
    }

    @Test
    @DisplayName("TC-PRC-04 units < 1 → IllegalArgumentException")
    void unitsAtLeastOne() {
        assertThatThrownBy(() -> price("120", 0, "0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> price("120", -1, "0")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("TC-PRC-05 rate / discountPct เป็น null → IllegalArgumentException (ไม่ใช่ NPE)")
    void nullArguments() {
        assertThatThrownBy(() -> PriceCalculator.calculate(null, 1, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PriceCalculator.calculate(BigDecimal.TEN, 1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
