package com.cosync.booking.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.cosync.booking.entity.enumtype.EquipmentStatus;
import com.cosync.booking.entity.enumtype.LoanResult;

/**
 * ตาราง 2.4 / BR-32: คะแนนลด 0–1 → NORMAL คืน 100% AVAILABLE · 2–4 → MINOR 50% AVAILABLE
 * · ≥ 5 หรือใช้งานไม่ได้ → MAJOR 0% MAINTENANCE
 */
class LoanAssessmentTest {

    private static final BigDecimal DEPOSIT = new BigDecimal("300.00");

    @ParameterizedTest(name = "{0} → {1} unusable={2}: ลด {3} {4} คืน {5} อุปกรณ์ {6}")
    @CsvSource({
            "9, 9, false, 0,  NORMAL, 300.00, AVAILABLE",
            "9, 8, false, 1,  NORMAL, 300.00, AVAILABLE",
            "9, 7, false, 2,  MINOR,  150.00, AVAILABLE",      // TC-11 ในแผนทดสอบ (ยอด wallet 590)
            "9, 5, false, 4,  MINOR,  150.00, AVAILABLE",
            "9, 4, false, 5,  MAJOR,  0.00,   MAINTENANCE",
            "10, 1, false, 9, MAJOR,  0.00,   MAINTENANCE",
            "9, 9, true,  0,  MAJOR,  0.00,   MAINTENANCE",    // ใช้งานไม่ได้ ไม่สนคะแนน
            "7, 9, false, -2, NORMAL, 300.00, AVAILABLE"       // คืนมาสภาพดีกว่าตอนยืม
    })
    @DisplayName("TC-LAS-01 ตาราง 2.4 ครบทุกขอบ")
    void table(int before, int after, boolean unusable, int drop, LoanResult result,
               String refund, EquipmentStatus statusAfter) {
        Assessment a = LoanAssessment.assess(before, after, unusable, DEPOSIT);

        assertThat(a.drop()).isEqualTo(drop);
        assertThat(a.result()).isEqualTo(result);
        assertThat(a.depositRefund()).isEqualByComparingTo(refund);
        assertThat(a.equipmentStatusAfter()).isEqualTo(statusAfter);
    }

    @Test
    @DisplayName("TC-LAS-02 เสียหายเล็กน้อย ต้องไม่ส่งของไปซ่อม (MINOR → AVAILABLE) · เสียหายหนัก ต้องส่งซ่อม")
    void minorStaysAvailableMajorGoesToRepair() {
        assertThat(LoanAssessment.assess(9, 7, false, DEPOSIT).equipmentStatusAfter())
                .isEqualTo(EquipmentStatus.AVAILABLE);
        assertThat(LoanAssessment.assess(9, 4, false, DEPOSIT).equipmentStatusAfter())
                .isEqualTo(EquipmentStatus.MAINTENANCE);
    }

    @Test
    @DisplayName("TC-LAS-03 เงินประกันมีเศษ: 50% ของ 255.55 = 127.775 → ปัดลง 127.77")
    void refundRoundsDown() {
        Assessment a = LoanAssessment.assess(9, 6, false, new BigDecimal("255.55"));

        assertThat(a.depositRefund()).isEqualByComparingTo("127.77");
        assertThat(a.depositRefund().scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("TC-LAS-04 คะแนนนอกช่วง 1–10 (0, 11, -1) → IllegalArgumentException")
    void scoreOutOfRange() {
        assertThatThrownBy(() -> LoanAssessment.assess(0, 5, false, DEPOSIT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoanAssessment.assess(9, 0, false, DEPOSIT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoanAssessment.assess(11, 5, false, DEPOSIT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoanAssessment.assess(9, -1, false, DEPOSIT)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("TC-LAS-05 ขอบคะแนน 1 และ 10 ใช้ได้")
    void scoreBoundaries() {
        assertThat(LoanAssessment.assess(10, 10, false, DEPOSIT).result()).isEqualTo(LoanResult.NORMAL);
        assertThat(LoanAssessment.assess(1, 1, false, DEPOSIT).result()).isEqualTo(LoanResult.NORMAL);
    }
}
