package com.cosync.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Optional;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import com.cosync.booking.client.IdentityClient;
import com.cosync.booking.client.WalletClient;
import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.WalletUnavailableException;
import com.cosync.booking.dto.booking.CancelPreviewResponse;
import com.cosync.booking.dto.setting.BookingSettingsRequest;
import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.BookingParticipant;
import com.cosync.booking.entity.BookingParticipantId;
import com.cosync.booking.entity.BookingSetting;
import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.Zone;
import com.cosync.booking.entity.enumtype.BookingStatus;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.repository.BookingParticipantRepository;
import com.cosync.booking.repository.BookingRepository;
import com.cosync.booking.repository.BookingSettingRepository;
import com.cosync.booking.repository.ResourceRepository;
import com.cosync.booking.repository.ServiceRateRepository;

/**
 * B-08: previewCancel · cancel
 * ใบจองเริ่ม 10 ธ.ค. 14:00-16:00 ไทย (07:00Z) · จ่ายแล้ว (CONFIRMED) · ราคา 240.00
 * เวลา "ตอนนี้" ของแต่ละเคสคิดย้อนจากเวลาเริ่ม · เส้นแบ่ง 100/50/0 อ่านจาก booking_setting (ไม่ฝังเลขในเทสต์)
 */
@ExtendWith(MockitoExtension.class)
class BookingServiceCancelTest {

    private static final Instant PAID_AT = Instant.parse("2026-12-03T03:00:00Z");
    private static final Instant START = Instant.parse("2026-12-10T07:00:00Z");
    private static final Instant END = Instant.parse("2026-12-10T09:00:00Z");

    private static final Long BOOKING_ID = 192L;
    private static final Long NUT = 12L;
    private static final Long MINT = 45L;
    private static final Long STRANGER = 99L;

    private static final BigDecimal PRICE = new BigDecimal("240.00");
    private static final String NOTE = "B-ROOM-01 14:00-16:00";

    @Mock ResourceRepository resourceRepo;
    @Mock BookingSettingRepository settingRepo;
    @Mock ServiceRateRepository rateRepo;
    @Mock BookingRepository bookingRepo;
    @Mock BookingParticipantRepository participantRepo;
    @Mock IdentityClient identityClient;
    @Mock WalletClient walletClient;

    Resource room;
    int fullHours;
    int halfHours;

    @BeforeEach
    void setUp() throws Exception {
        room = withId(Resource.bookable(new Zone("B"), "B-ROOM-01", ServiceType.MEETING, 4, null, null), 6L);
        BookingSetting setting = seedSetting();
        fullHours = setting.getCancelFullRefundHours();
        halfHours = setting.getCancelHalfRefundHours();
        lenient().when(settingRepo.findById(BookingSetting.SINGLETON_ID)).thenReturn(Optional.of(setting));
    }

    // ---------------------------------------------------------------- helpers

    /** service ที่ "ตอนนี้" = เวลาเริ่ม ลบระยะที่ให้ */
    private BookingService serviceBeforeStart(Duration beforeStart) {
        return serviceAt(START.minus(beforeStart));
    }

    private BookingService serviceAt(Instant instant) {
        return new BookingService(resourceRepo, settingRepo, rateRepo, Clock.fixed(instant, ZoneOffset.UTC),
                bookingRepo, participantRepo, identityClient, walletClient);
    }

    private static <T> T withId(T entity, Long id) {
        ReflectionTestUtils.setField(entity, "id", id);
        return entity;
    }

    private static BookingSetting seedSetting() throws Exception {
        Constructor<BookingSetting> c = BookingSetting.class.getDeclaredConstructor();
        c.setAccessible(true);
        BookingSetting s = c.newInstance();
        s.update(new BookingSettingsRequest(LocalTime.of(8, 0), LocalTime.of(22, 0), 30, 10, 15, 15, 30, 24, 2, 3, 3),
                "SYSTEM");
        return s;
    }

    private Booking confirmed(BigDecimal price) {
        Booking b = withId(Booking.hold(NUT, room, START, END, price, PAID_AT, 10), BOOKING_ID);
        b.confirm(PAID_AT);
        return b;
    }

    /** ใบจองที่จ่ายแล้ว และ service หา "ตอนล็อก" (ใช้กับ cancel) */
    private Booking lockable(BigDecimal price) {
        Booking b = confirmed(price);
        when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(b));
        return b;
    }

    /** ใบจองที่จ่ายแล้ว และ service หา "ไม่ล็อก" (ใช้กับ previewCancel) */
    private Booking readable(BigDecimal price) {
        Booking b = confirmed(price);
        when(bookingRepo.findById(BOOKING_ID)).thenReturn(Optional.of(b));
        return b;
    }

    private static void assertApi(HttpStatus status, String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }

    private void activeParticipant(Booking b) {
        when(participantRepo.findById(new BookingParticipantId(BOOKING_ID, MINT)))
                .thenReturn(Optional.of(new BookingParticipant(b, MINT, PAID_AT)));
        when(participantRepo.findById(new BookingParticipantId(BOOKING_ID, STRANGER))).thenReturn(Optional.empty());
    }

    // ================================================================ previewCancel

    @Nested
    @DisplayName("previewCancel")
    class Preview {

        @Test
        @DisplayName("TC-BKX-01 ก่อนเริ่มพอดีตามเส้นเต็ม → 100% · คืนเต็มราคา · ชั่วโมงตรงเส้น")
        void fullRefund_boundary() {
            readable(PRICE);

            CancelPreviewResponse r = serviceBeforeStart(Duration.ofHours(fullHours)).previewCancel(NUT, BOOKING_ID);

            assertThat(r.refundPct()).isEqualTo(100);
            assertThat(r.refundAmount()).isEqualByComparingTo(PRICE);
            assertThat(r.hoursBeforeStart()).isEqualByComparingTo(BigDecimal.valueOf(fullHours));
        }

        @Test
        @DisplayName("TC-BKX-02 ขาดเส้นเต็มไป 1 วินาที → 50% · คืนครึ่งราคา · ชั่วโมงปัดลง (ไม่แสดงเท่าเส้นเต็ม)")
        void halfRefund_justUnderFull() {
            readable(PRICE);

            CancelPreviewResponse r = serviceBeforeStart(Duration.ofHours(fullHours).minusSeconds(1))
                    .previewCancel(NUT, BOOKING_ID);

            assertThat(r.refundPct()).isEqualTo(50);
            assertThat(r.refundAmount()).isEqualByComparingTo("120.00");
            assertThat(r.hoursBeforeStart()).isEqualByComparingTo(BigDecimal.valueOf(fullHours).subtract(new BigDecimal("0.01")));
        }

        @Test
        @DisplayName("TC-BKX-03 ก่อนเริ่มพอดีตามเส้นครึ่ง → 50%")
        void halfRefund_boundary() {
            readable(PRICE);

            CancelPreviewResponse r = serviceBeforeStart(Duration.ofHours(halfHours)).previewCancel(NUT, BOOKING_ID);

            assertThat(r.refundPct()).isEqualTo(50);
            assertThat(r.refundAmount()).isEqualByComparingTo("120.00");
        }

        @Test
        @DisplayName("TC-BKX-04 ขาดเส้นครึ่งไป 1 วินาที → 0% · คืน 0.00")
        void noRefund_justUnderHalf() {
            readable(PRICE);

            CancelPreviewResponse r = serviceBeforeStart(Duration.ofHours(halfHours).minusSeconds(1))
                    .previewCancel(NUT, BOOKING_ID);

            assertThat(r.refundPct()).isZero();
            assertThat(r.refundAmount()).isEqualByComparingTo("0.00");
        }

        @Test
        @DisplayName("TC-BKX-05 ก่อนเริ่ม 90 นาที → ชั่วโมงเป็น 1.50")
        void hoursFormat() {
            readable(PRICE);

            CancelPreviewResponse r = serviceBeforeStart(Duration.ofMinutes(90)).previewCancel(NUT, BOOKING_ID);

            assertThat(r.hoursBeforeStart()).isEqualByComparingTo("1.50");
        }

        @Test
        @DisplayName("TC-BKX-06 ปัดเศษเงินลง: 241.01 คืน 50% = 120.50 (ไม่ใช่ 120.51)")
        void roundsDown() {
            readable(new BigDecimal("241.01"));

            CancelPreviewResponse r = serviceBeforeStart(Duration.ofHours(halfHours)).previewCancel(NUT, BOOKING_ID);

            assertThat(r.refundAmount()).isEqualByComparingTo("120.50");
        }

        @Test
        @DisplayName("TC-BKX-07 preview ไม่เปลี่ยนใบจอง · ไม่เรียก wallet · ไม่ล็อกแถว")
        void readOnly() {
            Booking b = readable(PRICE);

            serviceBeforeStart(Duration.ofHours(fullHours)).previewCancel(NUT, BOOKING_ID);

            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
            assertThat(b.getRefundAmount()).isNull();
            assertThat(b.getCancelledAt()).isNull();
            verifyNoInteractions(walletClient);
            verify(bookingRepo, never()).findByIdForUpdate(anyLong());
        }

        @Test
        @DisplayName("TC-BKX-08 เริ่มแล้ว (ตอนนี้ = เวลาเริ่มพอดี) → 409 NOT_CANCELLABLE")
        void started_boundary() {
            readable(PRICE);

            assertApi(HttpStatus.CONFLICT, "NOT_CANCELLABLE", () -> serviceAt(START).previewCancel(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKX-09 เลยเวลาเริ่มไปแล้ว → 409 NOT_CANCELLABLE")
        void started_after() {
            readable(PRICE);

            assertApi(HttpStatus.CONFLICT, "NOT_CANCELLABLE",
                    () -> serviceAt(START.plusSeconds(600)).previewCancel(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKX-10 ยังไม่จ่าย (PENDING_PAYMENT) → 409 NOT_CANCELLABLE")
        void notPaid() {
            Booking b = withId(Booking.hold(NUT, room, START, END, PRICE, PAID_AT, 10), BOOKING_ID);
            when(bookingRepo.findById(BOOKING_ID)).thenReturn(Optional.of(b));

            assertApi(HttpStatus.CONFLICT, "NOT_CANCELLABLE",
                    () -> serviceBeforeStart(Duration.ofHours(fullHours)).previewCancel(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKX-11 ยกเลิกไปแล้ว → 409 NOT_CANCELLABLE")
        void alreadyCancelled() {
            Booking b = readable(PRICE);
            b.cancel(PAID_AT, PRICE);

            assertApi(HttpStatus.CONFLICT, "NOT_CANCELLABLE",
                    () -> serviceBeforeStart(Duration.ofHours(fullHours)).previewCancel(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKX-12 ผู้ร่วมดู preview → 403 NOT_BOOKING_OWNER · คนนอก → 404 · ไม่มีใบจอง → 404")
        void notOwner() {
            Booking b = readable(PRICE);
            activeParticipant(b);
            BookingService service = serviceBeforeStart(Duration.ofHours(fullHours));

            assertApi(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", () -> service.previewCancel(MINT, BOOKING_ID));
            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.previewCancel(STRANGER, BOOKING_ID));

            when(bookingRepo.findById(BOOKING_ID)).thenReturn(Optional.empty());
            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.previewCancel(NUT, BOOKING_ID));
        }
    }

    // ================================================================ cancel

    @Nested
    @DisplayName("cancel")
    class Cancel {

        @Test
        @DisplayName("TC-BKX-20 ยกเลิกก่อนเส้นเต็ม → คืนเต็มราคา · เรียก wallet ด้วยยอด/note ถูก · CANCELLED + refundAmount + cancelledAt")
        void fullRefund() {
            Booking b = lockable(PRICE);
            BookingService service = serviceBeforeStart(Duration.ofHours(fullHours));

            service.cancel(NUT, BOOKING_ID);

            verify(walletClient).credit(NUT, new BigDecimal("240.00"), BOOKING_ID, NOTE);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CANCELLED);
            assertThat(b.getRefundAmount()).isEqualByComparingTo(PRICE);
            assertThat(b.getCancelledAt()).isEqualTo(START.minus(Duration.ofHours(fullHours)));
        }

        @Test
        @DisplayName("TC-BKX-21 ยกเลิกช่วงคืนครึ่ง → คืน 120.00")
        void halfRefund() {
            Booking b = lockable(PRICE);

            serviceBeforeStart(Duration.ofHours(halfHours)).cancel(NUT, BOOKING_ID);

            verify(walletClient).credit(NUT, new BigDecimal("120.00"), BOOKING_ID, NOTE);
            assertThat(b.getRefundAmount()).isEqualByComparingTo("120.00");
        }

        @Test
        @DisplayName("TC-BKX-22 เศษเงินปัดลง: 241.01 คืน 50% = 120.50 ทั้งที่ส่ง wallet และที่บันทึก")
        void roundsDown() {
            Booking b = lockable(new BigDecimal("241.01"));

            serviceBeforeStart(Duration.ofHours(halfHours)).cancel(NUT, BOOKING_ID);

            verify(walletClient).credit(NUT, new BigDecimal("120.50"), BOOKING_ID, NOTE);
            assertThat(b.getRefundAmount()).isEqualByComparingTo("120.50");
        }

        @Test
        @DisplayName("TC-BKX-23 ยกเลิกใกล้เวลา (0%) → ไม่เรียก wallet · CANCELLED · refundAmount = 0")
        void noRefund_skipsWallet() {
            Booking b = lockable(PRICE);

            serviceBeforeStart(Duration.ofHours(halfHours).minusSeconds(1)).cancel(NUT, BOOKING_ID);

            verifyNoInteractions(walletClient);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CANCELLED);
            assertThat(b.getRefundAmount()).isEqualByComparingTo("0.00");
        }

        @Test
        @DisplayName("TC-BKX-24 wallet ล่ม → WalletUnavailableException · ใบจองยัง CONFIRMED · ไม่มี refund / cancelledAt")
        void walletDown() {
            Booking b = lockable(PRICE);
            doThrow(new WalletUnavailableException())
                    .when(walletClient).credit(anyLong(), any(), anyLong(), anyString());

            assertThatThrownBy(() -> serviceBeforeStart(Duration.ofHours(fullHours)).cancel(NUT, BOOKING_ID))
                    .isInstanceOf(WalletUnavailableException.class);

            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
            assertThat(b.getRefundAmount()).isNull();
            assertThat(b.getCancelledAt()).isNull();
        }

        @Test
        @DisplayName("TC-BKX-25 ยกเลิกซ้ำ (CANCELLED แล้ว) → 409 NOT_CANCELLABLE · ไม่เรียก wallet (ไม่คืนเงินซ้ำ)")
        void cancelTwice() {
            lockable(PRICE);
            BookingService service = serviceBeforeStart(Duration.ofHours(fullHours));
            service.cancel(NUT, BOOKING_ID);

            assertApi(HttpStatus.CONFLICT, "NOT_CANCELLABLE", () -> service.cancel(NUT, BOOKING_ID));
            verify(walletClient).credit(anyLong(), any(), anyLong(), anyString());   // ครั้งเดียวเท่านั้น
        }

        @Test
        @DisplayName("TC-BKX-26 ยังไม่จ่าย → 409 NOT_CANCELLABLE · ไม่เรียก wallet")
        void notPaid() {
            Booking b = withId(Booking.hold(NUT, room, START, END, PRICE, PAID_AT, 10), BOOKING_ID);
            when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(b));

            assertApi(HttpStatus.CONFLICT, "NOT_CANCELLABLE",
                    () -> serviceBeforeStart(Duration.ofHours(fullHours)).cancel(NUT, BOOKING_ID));
            verifyNoInteractions(walletClient);
        }

        @Test
        @DisplayName("TC-BKX-27 เริ่มแล้ว (ตอนนี้ = เวลาเริ่มพอดี) → 409 NOT_CANCELLABLE · ไม่เรียก wallet · สถานะไม่เปลี่ยน")
        void started() {
            Booking b = lockable(PRICE);

            assertApi(HttpStatus.CONFLICT, "NOT_CANCELLABLE", () -> serviceAt(START).cancel(NUT, BOOKING_ID));

            verifyNoInteractions(walletClient);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        }

        @Test
        @DisplayName("TC-BKX-28 ผู้ร่วมกดยกเลิก → 403 NOT_BOOKING_OWNER · คนนอก → 404 · ไม่เรียก wallet · ใบจองไม่เปลี่ยน")
        void notOwner() {
            Booking b = lockable(PRICE);
            activeParticipant(b);
            BookingService service = serviceBeforeStart(Duration.ofHours(fullHours));

            assertApi(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", () -> service.cancel(MINT, BOOKING_ID));
            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.cancel(STRANGER, BOOKING_ID));

            verifyNoInteractions(walletClient);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        }

        @Test
        @DisplayName("TC-BKX-29 ไม่มีใบจองนี้ → 404 BOOKING_NOT_FOUND")
        void notFound() {
            when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.empty());

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND",
                    () -> serviceBeforeStart(Duration.ofHours(fullHours)).cancel(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKX-30 cancel ล็อกแถว (findByIdForUpdate) ไม่ใช่ findById ธรรมดา")
        void locksRow() {
            lockable(PRICE);

            serviceBeforeStart(Duration.ofHours(fullHours)).cancel(NUT, BOOKING_ID);

            verify(bookingRepo).findByIdForUpdate(BOOKING_ID);
            verify(bookingRepo, never()).findById(anyLong());
        }
    }

    // ================================================================ transaction

    @Nested
    @DisplayName("transaction")
    class Tx {

        @Test
        @DisplayName("TC-BKX-40 cancel ต้อง @Transactional แบบเขียนได้ (ไม่งั้นล็อกไม่ได้และไม่บันทึก) · previewCancel ต้อง readOnly")
        void annotations() throws Exception {
            Transactional cancel = BookingService.class.getMethod("cancel", Long.class, Long.class)
                    .getAnnotation(Transactional.class);
            Transactional preview = BookingService.class.getMethod("previewCancel", Long.class, Long.class)
                    .getAnnotation(Transactional.class);

            assertThat(cancel).as("cancel ต้องมี @Transactional").isNotNull();
            assertThat(cancel.readOnly()).as("cancel ห้าม readOnly").isFalse();
            assertThat(cancel.noRollbackFor()).as("503 ต้อง rollback ห้ามใส่ noRollbackFor").isEmpty();
            assertThat(preview).as("previewCancel ต้องมี @Transactional").isNotNull();
            assertThat(preview.readOnly()).isTrue();
        }
    }
}
