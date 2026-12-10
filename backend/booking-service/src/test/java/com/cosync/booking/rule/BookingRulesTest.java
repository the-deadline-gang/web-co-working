package com.cosync.booking.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cosync.booking.common.ThaiDateRange;

/**
 * BR-10, BR-11: ชั่วโมงเต็ม · ไม่อยู่ในอดีต · 08:00–22:00 วันเดียวกัน (เวลาไทย) · ล่วงหน้าไม่เกิน 30 วัน
 * ทุกเวลาใน test เขียนเป็นเวลาไทยแล้วแปลงเป็น Instant เหมือนที่หน้าบ้านส่งมา
 */
class BookingRulesTest {

    private static final LocalTime OPEN = LocalTime.of(8, 0);
    private static final LocalTime CLOSE = LocalTime.of(22, 0);
    private static final int AHEAD = 30;

    /** ตอนนี้ = 1 ธ.ค. 2026 10:00 เวลาไทย */
    private static final Instant NOW = th(2026, 12, 1, 10, 0);

    private static Instant th(int y, int mo, int d, int h, int mi) {
        return LocalDateTime.of(y, mo, d, h, mi).atZone(ThaiDateRange.TH).toInstant();
    }

    private static Instant th(int y, int mo, int d, int h) {
        return th(y, mo, d, h, 0);
    }

    private static SlotViolation check(Instant start, Instant end) {
        return BookingRules.check(start, end, NOW, OPEN, CLOSE, AHEAD);
    }

    // ---------------------------------------------------------------- ผ่าน

    @Test
    @DisplayName("TC-BKR-01 ช่วงปกติ / ขอบเปิด 08:00 / ขอบปิด 22:00 / ทั้งวัน → ผ่าน (null)")
    void valid() {
        assertThat(check(th(2026, 12, 2, 14), th(2026, 12, 2, 16))).isNull();
        assertThat(check(th(2026, 12, 2, 8), th(2026, 12, 2, 9))).isNull();
        assertThat(check(th(2026, 12, 2, 21), th(2026, 12, 2, 22))).isNull();
        assertThat(check(th(2026, 12, 2, 8), th(2026, 12, 2, 22))).isNull();
    }

    @Test
    @DisplayName("TC-BKR-02 เริ่มตรงกับเวลาตอนนี้พอดี (10:00) → ยังไม่ใช่อดีต ผ่าน")
    void startsExactlyNow() {
        assertThat(check(th(2026, 12, 1, 10), th(2026, 12, 1, 11))).isNull();
    }

    // ---------------------------------------------------------------- INVALID_TIME_RANGE

    @Test
    @DisplayName("TC-BKR-03 ไม่ใช่ชั่วโมงเต็ม (นาที / วินาที) → INVALID_TIME_RANGE")
    void notWholeHour() {
        assertThat(check(th(2026, 12, 2, 14, 30), th(2026, 12, 2, 16))).isEqualTo(SlotViolation.INVALID_TIME_RANGE);
        assertThat(check(th(2026, 12, 2, 14), th(2026, 12, 2, 15, 30))).isEqualTo(SlotViolation.INVALID_TIME_RANGE);
        assertThat(check(th(2026, 12, 2, 14).plusSeconds(1), th(2026, 12, 2, 16))).isEqualTo(SlotViolation.INVALID_TIME_RANGE);
    }

    @Test
    @DisplayName("TC-BKR-04 end ก่อน start → INVALID_TIME_RANGE")
    void endBeforeStart() {
        assertThat(check(th(2026, 12, 2, 16), th(2026, 12, 2, 14))).isEqualTo(SlotViolation.INVALID_TIME_RANGE);
    }

    @Test
    @DisplayName("TC-BKR-05 end = start (0 ชม.) → INVALID_TIME_RANGE (ถ้าหลุดไป PriceCalculator จะ throw เพราะ units = 0)")
    void zeroLength() {
        assertThat(check(th(2026, 12, 2, 14), th(2026, 12, 2, 14))).isEqualTo(SlotViolation.INVALID_TIME_RANGE);
    }

    // ---------------------------------------------------------------- DATE_IN_PAST

    @Test
    @DisplayName("TC-BKR-06 เริ่มก่อนตอนนี้ (09:00 วันนี้ / เมื่อวาน) → DATE_IN_PAST")
    void inThePast() {
        assertThat(check(th(2026, 12, 1, 9), th(2026, 12, 1, 11))).isEqualTo(SlotViolation.DATE_IN_PAST);
        assertThat(check(th(2026, 11, 30, 14), th(2026, 11, 30, 16))).isEqualTo(SlotViolation.DATE_IN_PAST);
    }

    @Test
    @DisplayName("TC-BKR-07 ลำดับการตรวจ: 09:30 เมื่อวาน ผิดทั้ง 2 ข้อ → ได้ INVALID_TIME_RANGE ก่อน")
    void invalidRangeCheckedFirst() {
        assertThat(check(th(2026, 11, 30, 9, 30), th(2026, 11, 30, 11))).isEqualTo(SlotViolation.INVALID_TIME_RANGE);
    }

    // ---------------------------------------------------------------- OUTSIDE_OPENING_HOURS

    @Test
    @DisplayName("TC-BKR-08 เริ่มก่อนเปิด / จบหลังปิด / เริ่มตอนปิด → OUTSIDE_OPENING_HOURS")
    void outsideHours() {
        assertThat(check(th(2026, 12, 2, 7), th(2026, 12, 2, 9))).isEqualTo(SlotViolation.OUTSIDE_OPENING_HOURS);
        assertThat(check(th(2026, 12, 2, 21), th(2026, 12, 2, 23))).isEqualTo(SlotViolation.OUTSIDE_OPENING_HOURS);
        assertThat(check(th(2026, 12, 2, 22), th(2026, 12, 2, 23))).isEqualTo(SlotViolation.OUTSIDE_OPENING_HOURS);
    }

    @Test
    @DisplayName("TC-BKR-09 ข้ามคืน 21:00 → 09:00 พรุ่งนี้ (เวลาแต่ละตัวอยู่ในช่วงเปิด แต่คนละวัน) → OUTSIDE_OPENING_HOURS")
    void overnight() {
        assertThat(check(th(2026, 12, 2, 21), th(2026, 12, 3, 9))).isEqualTo(SlotViolation.OUTSIDE_OPENING_HOURS);
    }

    @Test
    @DisplayName("TC-BKR-10 เทียบเวลาไทยไม่ใช่ UTC: 08:00 ไทย = 01:00 UTC ต้องผ่าน · 22:00–23:00 ไทย = 15:00 UTC ต้องไม่ผ่าน")
    void usesThaiTimeNotUtc() {
        Instant eightThai = Instant.parse("2026-12-02T01:00:00Z");
        Instant nineThai = Instant.parse("2026-12-02T02:00:00Z");
        assertThat(check(eightThai, nineThai)).isNull();

        Instant tenPmThai = Instant.parse("2026-12-02T15:00:00Z");
        Instant elevenPmThai = Instant.parse("2026-12-02T16:00:00Z");
        assertThat(check(tenPmThai, elevenPmThai)).isEqualTo(SlotViolation.OUTSIDE_OPENING_HOURS);
    }

    @Test
    @DisplayName("TC-BKR-11 เวลาเปิด-ปิดมาจากค่าตั้ง: เปลี่ยนเป็น 10:00–18:00 แล้ว 09:00 กับ 18:00–19:00 ไม่ผ่าน")
    void customOpeningHours() {
        LocalTime open = LocalTime.of(10, 0);
        LocalTime close = LocalTime.of(18, 0);

        assertThat(BookingRules.check(th(2026, 12, 2, 9), th(2026, 12, 2, 11), NOW, open, close, AHEAD))
                .isEqualTo(SlotViolation.OUTSIDE_OPENING_HOURS);
        assertThat(BookingRules.check(th(2026, 12, 2, 18), th(2026, 12, 2, 19), NOW, open, close, AHEAD))
                .isEqualTo(SlotViolation.OUTSIDE_OPENING_HOURS);
        assertThat(BookingRules.check(th(2026, 12, 2, 10), th(2026, 12, 2, 18), NOW, open, close, AHEAD)).isNull();
    }

    // ---------------------------------------------------------------- BOOK_AHEAD_LIMIT

    @Test
    @DisplayName("TC-BKR-12 ล่วงหน้า 30 วัน (31 ธ.ค.) ผ่านทั้งวัน · 31 วัน (1 ม.ค.) ไม่ผ่าน")
    void bookAhead() {
        assertThat(check(th(2026, 12, 31, 8), th(2026, 12, 31, 9))).isNull();
        assertThat(check(th(2026, 12, 31, 21), th(2026, 12, 31, 22))).isNull();     // ไม่ใช่ now + 30×24 ชม.
        assertThat(check(th(2027, 1, 1, 8), th(2027, 1, 1, 9))).isEqualTo(SlotViolation.BOOK_AHEAD_LIMIT);
    }

    @Test
    @DisplayName("TC-BKR-13 ตอนนี้ 00:30 ไทย (UTC ยังเป็นเมื่อวาน) → 'วันนี้' ต้องเป็นวันที่ไทย จอง 31 ธ.ค. ได้")
    void todayIsThaiDate() {
        Instant justAfterMidnight = th(2026, 12, 1, 0, 30);     // = 2026-11-30T17:30Z

        assertThat(BookingRules.check(th(2026, 12, 31, 8), th(2026, 12, 31, 9),
                justAfterMidnight, OPEN, CLOSE, AHEAD)).isNull();
        assertThat(BookingRules.check(th(2027, 1, 1, 8), th(2027, 1, 1, 9),
                justAfterMidnight, OPEN, CLOSE, AHEAD)).isEqualTo(SlotViolation.BOOK_AHEAD_LIMIT);
    }

    // ---------------------------------------------------------------- hours

    @Test
    @DisplayName("TC-BKR-14 hours: 14–16 = 2 · 08–22 = 14 · 1 ชม. = 1")
    void hours() {
        assertThat(BookingRules.hours(th(2026, 12, 2, 14), th(2026, 12, 2, 16))).isEqualTo(2);
        assertThat(BookingRules.hours(th(2026, 12, 2, 8), th(2026, 12, 2, 22))).isEqualTo(14);
        assertThat(BookingRules.hours(th(2026, 12, 2, 21), th(2026, 12, 2, 22))).isEqualTo(1);
    }

    // ---------------------------------------------------------------- atThai / checkSlot (ใช้ร่วมกันใน /availability และ POST /bookings)

    @Test
    @DisplayName("TC-BKR-15 atThai: 10 ธ.ค. 08:00 ไทย = 01:00 UTC")
    void atThai() {
        assertThat(BookingRules.atThai(java.time.LocalDate.of(2026, 12, 10), LocalTime.of(8, 0)))
                .isEqualTo(Instant.parse("2026-12-10T01:00:00Z"));
    }

    @Test
    @DisplayName("TC-BKR-16 checkSlot Day Pass วันนี้ ตอนนี้ 10:00 (เลยเวลาเปิด) → ผ่าน · check() เดิมจะได้ DATE_IN_PAST")
    void checkSlot_dayPassTodayAfterOpening() {
        Instant open = th(2026, 12, 1, 8);
        Instant close = th(2026, 12, 1, 22);

        assertThat(BookingRules.checkSlot(true, open, close, NOW, OPEN, CLOSE, AHEAD)).isNull();
        assertThat(BookingRules.check(open, close, NOW, OPEN, CLOSE, AHEAD)).isEqualTo(SlotViolation.DATE_IN_PAST);
    }

    @Test
    @DisplayName("TC-BKR-17 checkSlot Day Pass วันนี้ ตอนนี้ 22:30 / 22:00 พอดี / เมื่อวาน → DATE_IN_PAST")
    void checkSlot_dayPassClosed() {
        Instant open = th(2026, 12, 1, 8);
        Instant close = th(2026, 12, 1, 22);

        assertThat(BookingRules.checkSlot(true, open, close, th(2026, 12, 1, 22, 30), OPEN, CLOSE, AHEAD))
                .isEqualTo(SlotViolation.DATE_IN_PAST);
        assertThat(BookingRules.checkSlot(true, open, close, th(2026, 12, 1, 22), OPEN, CLOSE, AHEAD))
                .isEqualTo(SlotViolation.DATE_IN_PAST);
        assertThat(BookingRules.checkSlot(true, th(2026, 11, 30, 8), th(2026, 11, 30, 22), NOW, OPEN, CLOSE, AHEAD))
                .isEqualTo(SlotViolation.DATE_IN_PAST);
    }

    @Test
    @DisplayName("TC-BKR-18 checkSlot Day Pass ล่วงหน้า 31 วัน → BOOK_AHEAD_LIMIT (checkNow ไม่ทำให้ด่านอื่นหาย)")
    void checkSlot_dayPassStillChecksAhead() {
        assertThat(BookingRules.checkSlot(true, th(2027, 1, 1, 8), th(2027, 1, 1, 22), NOW, OPEN, CLOSE, AHEAD))
                .isEqualTo(SlotViolation.BOOK_AHEAD_LIMIT);
        assertThat(BookingRules.checkSlot(true, th(2026, 12, 31, 8), th(2026, 12, 31, 22), NOW, OPEN, CLOSE, AHEAD))
                .isNull();
    }

    @Test
    @DisplayName("TC-BKR-19 checkSlot ห้องประชุม (ไม่ใช่ Day Pass) ใช้ now ตามปกติ: วันนี้ 09:00 ตอน 10:00 → DATE_IN_PAST")
    void checkSlot_roomUsesRealNow() {
        assertThat(BookingRules.checkSlot(false, th(2026, 12, 1, 9), th(2026, 12, 1, 11), NOW, OPEN, CLOSE, AHEAD))
                .isEqualTo(SlotViolation.DATE_IN_PAST);
        assertThat(BookingRules.checkSlot(false, th(2026, 12, 2, 14), th(2026, 12, 2, 16), NOW, OPEN, CLOSE, AHEAD))
                .isNull();
    }
}
