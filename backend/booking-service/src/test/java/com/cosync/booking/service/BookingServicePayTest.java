package com.cosync.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Map;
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
 * B-07: pay · extendHold
 * "ตอนนี้" = 3 ธ.ค. 2026 10:00 เวลาไทย (03:00Z) · hold 10 นาที → holdUntil = 03:10Z · ต่อเวลาอีก 15 นาที → 03:25Z
 * ใบจองเริ่ม 10 ธ.ค. 14:00-16:00 ไทย · ราคา 240.00
 * ตัวละคร: NUT = เจ้าของ · MINT = ผู้ร่วม · STRANGER = คนนอก
 */
@ExtendWith(MockitoExtension.class)
class BookingServicePayTest {

    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final Instant HOLD_UNTIL = Instant.parse("2026-12-03T03:10:00Z");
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

    BookingService service;
    Resource room;
    int extendMinutes;

    @BeforeEach
    void setUp() throws Exception {
        service = serviceAt(NOW);
        room = withId(Resource.bookable(new Zone("B"), "B-ROOM-01", ServiceType.MEETING, 4, null, null), 6L);
        BookingSetting setting = seedSetting();
        extendMinutes = setting.getHoldExtendMinutes();
        org.mockito.Mockito.lenient().when(settingRepo.findById(BookingSetting.SINGLETON_ID))
                .thenReturn(Optional.of(setting));
    }

    // ---------------------------------------------------------------- helpers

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

    /** ใบจองของ NUT รอจ่าย (hold 10 นาที) */
    private Booking pending() {
        return pending(PRICE);
    }

    private Booking pending(BigDecimal price) {
        Booking b = withId(Booking.hold(NUT, room, START, END, price, NOW, 10), BOOKING_ID);
        when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(b));
        return b;
    }

    private static void assertApi(HttpStatus status, String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }

    private void activeParticipant(Booking b, Long userId) {
        when(participantRepo.findById(new BookingParticipantId(BOOKING_ID, userId)))
                .thenReturn(Optional.of(new BookingParticipant(b, userId, NOW.minusSeconds(3600))));
    }

    // ================================================================ pay

    @Nested
    @DisplayName("pay")
    class Pay {

        @Test
        @DisplayName("TC-BKY-01 เจ้าของจ่าย → เรียก wallet ด้วยราคา + note · CONFIRMED · paidAt = ตอนนี้ · holdUntil = null")
        void ok() {
            Booking b = pending();

            service.pay(NUT, BOOKING_ID);

            verify(walletClient).debit(NUT, PRICE, BOOKING_ID, NOTE);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
            assertThat(b.getPaidAt()).isEqualTo(NOW);
            assertThat(b.getHoldUntil()).isNull();
        }

        @Test
        @DisplayName("TC-BKY-02 กดจ่ายซ้ำตอน CONFIRMED แล้ว → ไม่เรียก wallet · ไม่เปลี่ยนอะไร (กดสองครั้งตัดครั้งเดียว)")
        void alreadyConfirmed() {
            Booking b = pending();
            b.confirm(NOW.minusSeconds(60));

            service.pay(NUT, BOOKING_ID);

            verifyNoInteractions(walletClient);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
            assertThat(b.getPaidAt()).isEqualTo(NOW.minusSeconds(60));
        }

        @Test
        @DisplayName("TC-BKY-03 ไม่มีใบจองนี้ → 404 BOOKING_NOT_FOUND · ไม่เรียก wallet")
        void notFound() {
            when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.empty());

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.pay(NUT, BOOKING_ID));
            verifyNoInteractions(walletClient);
        }

        @Test
        @DisplayName("TC-BKY-04 คนนอกกดจ่าย → 404 (ข้อความเดียวกับไม่มีใบจอง) · ไม่เรียก wallet · สถานะไม่เปลี่ยน")
        void stranger() {
            Booking b = pending();

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.pay(STRANGER, BOOKING_ID));
            verifyNoInteractions(walletClient);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
        }

        @Test
        @DisplayName("TC-BKY-05 ผู้ร่วมที่ยังอยู่กดจ่าย → 403 NOT_BOOKING_OWNER · ไม่เรียก wallet")
        void participant() {
            Booking b = pending();
            activeParticipant(b, MINT);

            assertApi(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", () -> service.pay(MINT, BOOKING_ID));
            verifyNoInteractions(walletClient);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
        }

        @Test
        @DisplayName("TC-BKY-06 สถานะ EXPIRED → 409 INVALID_STATE · ไม่เรียก wallet")
        void wrongStatus() {
            Booking b = pending();
            b.expire();

            assertApi(HttpStatus.CONFLICT, "INVALID_STATE", () -> service.pay(NUT, BOOKING_ID));
            verifyNoInteractions(walletClient);
        }

        @Test
        @DisplayName("TC-BKY-07 หมดเวลา hold (ตอนนี้ = holdUntil พอดี) → 409 HOLD_EXPIRED · ตั้ง EXPIRED เอง · ไม่เรียก wallet")
        void holdExpired_boundary() {
            Booking b = pending();

            assertApi(HttpStatus.CONFLICT, "HOLD_EXPIRED", () -> serviceAt(HOLD_UNTIL).pay(NUT, BOOKING_ID));

            assertThat(b.getStatus()).isEqualTo(BookingStatus.EXPIRED);
            assertThat(b.getHoldUntil()).isNull();
            verifyNoInteractions(walletClient);
        }

        @Test
        @DisplayName("TC-BKY-08 เหลืออีก 1 วินาทีก่อนหมดเวลา → จ่ายได้")
        void holdNotYetExpired() {
            Booking b = pending();

            serviceAt(HOLD_UNTIL.minusSeconds(1)).pay(NUT, BOOKING_ID);

            verify(walletClient).debit(NUT, PRICE, BOOKING_ID, NOTE);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        }

        @Test
        @DisplayName("TC-BKY-09 เงินไม่พอ (wallet 422) → ส่ง 422 + shortfall ต่อ · ใบจองยัง PENDING_PAYMENT · ยังมี holdUntil")
        void insufficientBalance() {
            Booking b = pending();
            doThrow(new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_BALANCE", "ยอดเงินไม่เพียงพอ",
                    Map.of("balance", "50.00", "shortfall", "190.00")))
                    .when(walletClient).debit(anyLong(), any(), anyLong(), anyString());

            assertThatThrownBy(() -> service.pay(NUT, BOOKING_ID)).isInstanceOfSatisfying(ApiException.class, e -> {
                assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
                assertThat(e.getCode()).isEqualTo("INSUFFICIENT_BALANCE");
                assertThat(e.getDetails()).containsEntry("shortfall", "190.00").containsEntry("balance", "50.00");
            });

            assertThat(b.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
            assertThat(b.getHoldUntil()).isEqualTo(HOLD_UNTIL);
            assertThat(b.getPaidAt()).isNull();
        }

        @Test
        @DisplayName("TC-BKY-10 wallet ล่ม → WalletUnavailableException (503) · ใบจองยัง PENDING_PAYMENT")
        void walletDown() {
            Booking b = pending();
            doThrow(new WalletUnavailableException())
                    .when(walletClient).debit(anyLong(), any(), anyLong(), anyString());

            assertThatThrownBy(() -> service.pay(NUT, BOOKING_ID)).isInstanceOf(WalletUnavailableException.class);

            assertThat(b.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
            assertThat(b.getPaidAt()).isNull();
        }

        @Test
        @DisplayName("TC-BKY-11 ราคา 0 (ส่วนลด 100%) → ไม่เรียก wallet · CONFIRMED เลย")
        void freeBooking() {
            Booking b = pending(BigDecimal.ZERO);

            service.pay(NUT, BOOKING_ID);

            verifyNoInteractions(walletClient);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        }

        @Test
        @DisplayName("TC-BKY-12 ต่อเวลาแล้วจ่ายนาทีที่ 12 → ผ่าน (10 + ต่ออีก = เกินนาทีที่ 12)")
        void payAfterExtend() {
            Booking b = pending();
            service.extendHold(NUT, BOOKING_ID);

            serviceAt(NOW.plusSeconds(12 * 60)).pay(NUT, BOOKING_ID);

            verify(walletClient).debit(NUT, PRICE, BOOKING_ID, NOTE);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        }

        @Test
        @DisplayName("TC-BKY-13 ไม่ต่อเวลาแล้วจ่ายนาทีที่ 12 → 409 HOLD_EXPIRED (คู่เปรียบเทียบกับข้อบน)")
        void payAfterTenWithoutExtend() {
            pending();

            assertApi(HttpStatus.CONFLICT, "HOLD_EXPIRED",
                    () -> serviceAt(NOW.plusSeconds(12 * 60)).pay(NUT, BOOKING_ID));
        }
    }

    // ================================================================ extendHold

    @Nested
    @DisplayName("extendHold")
    class ExtendHold {

        @Test
        @DisplayName("TC-BKY-20 ต่อเวลาครั้งแรก → holdUntil เพิ่มตาม booking_setting · holdExtended = true · ยังเป็น PENDING_PAYMENT")
        void ok() {
            Booking b = pending();

            service.extendHold(NUT, BOOKING_ID);

            assertThat(b.getHoldUntil()).isEqualTo(HOLD_UNTIL.plusSeconds(extendMinutes * 60L));
            assertThat(b.isHoldExtended()).isTrue();
            assertThat(b.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
            verifyNoInteractions(walletClient);
        }

        @Test
        @DisplayName("TC-BKY-21 ต่อครั้งที่สอง → 409 HOLD_ALREADY_EXTENDED (ไม่ใช่ 500) · holdUntil ไม่เปลี่ยน")
        void secondTime() {
            Booking b = pending();
            service.extendHold(NUT, BOOKING_ID);
            Instant afterFirst = b.getHoldUntil();

            assertApi(HttpStatus.CONFLICT, "HOLD_ALREADY_EXTENDED", () -> service.extendHold(NUT, BOOKING_ID));
            assertThat(b.getHoldUntil()).isEqualTo(afterFirst);
        }

        @Test
        @DisplayName("TC-BKY-22 หมดเวลาแล้ว → 409 HOLD_EXPIRED · ตั้ง EXPIRED เอง · ไม่ต่อ")
        void expired() {
            Booking b = pending();

            assertApi(HttpStatus.CONFLICT, "HOLD_EXPIRED", () -> serviceAt(HOLD_UNTIL).extendHold(NUT, BOOKING_ID));

            assertThat(b.getStatus()).isEqualTo(BookingStatus.EXPIRED);
            assertThat(b.isHoldExtended()).isFalse();
        }

        @Test
        @DisplayName("TC-BKY-23 จ่ายแล้ว (CONFIRMED) → 409 INVALID_STATE")
        void alreadyPaid() {
            Booking b = pending();
            b.confirm(NOW);

            assertApi(HttpStatus.CONFLICT, "INVALID_STATE", () -> service.extendHold(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKY-24 ผู้ร่วมกดต่อเวลา → 403 NOT_BOOKING_OWNER · คนนอก → 404 · ใบจองไม่เปลี่ยน")
        void notOwner() {
            Booking b = pending();
            activeParticipant(b, MINT);
            when(participantRepo.findById(new BookingParticipantId(BOOKING_ID, STRANGER))).thenReturn(Optional.empty());

            assertApi(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", () -> service.extendHold(MINT, BOOKING_ID));
            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.extendHold(STRANGER, BOOKING_ID));
            assertThat(b.isHoldExtended()).isFalse();
            assertThat(b.getHoldUntil()).isEqualTo(HOLD_UNTIL);
        }

        @Test
        @DisplayName("TC-BKY-25 ไม่มีใบจองนี้ → 404 BOOKING_NOT_FOUND")
        void notFound() {
            when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.empty());

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.extendHold(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKY-26 เหลืออีก 1 วินาทีก่อนหมดเวลา → ต่อได้")
        void lastSecond() {
            Booking b = pending();

            serviceAt(HOLD_UNTIL.minusSeconds(1)).extendHold(NUT, BOOKING_ID);

            assertThat(b.getHoldUntil()).isEqualTo(HOLD_UNTIL.plusSeconds(extendMinutes * 60L));
        }
    }

    // ================================================================ transaction

    @Nested
    @DisplayName("transaction")
    class Tx {

        @Test
        @DisplayName("TC-BKY-30 pay และ extendHold ต้อง noRollbackFor ApiException (ไม่งั้น EXPIRED ที่ตั้งเองจะหายตอน rollback)")
        void noRollbackForApiException() throws Exception {
            for (String name : new String[] {"pay", "extendHold"}) {
                Transactional tx = BookingService.class.getMethod(name, Long.class, Long.class)
                        .getAnnotation(Transactional.class);
                assertThat(tx).as(name + " ต้องมี @Transactional").isNotNull();
                assertThat(tx.noRollbackFor()).as(name).contains(ApiException.class);
            }
        }

        @Test
        @DisplayName("TC-BKY-31 WalletUnavailableException ต้องไม่ใช่ ApiException (503 ต้อง rollback ไม่ใช่ commit)")
        void walletUnavailableIsNotApiException() {
            assertThat(ApiException.class.isAssignableFrom(WalletUnavailableException.class)).isFalse();
        }

        @Test
        @DisplayName("TC-BKY-32 ไม่เรียก wallet ก่อนเช็กสิทธิ์/สถานะ/เวลา (never)")
        void walletNeverCalledOnRejections() {
            pending();
            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.pay(STRANGER, BOOKING_ID));
            assertApi(HttpStatus.CONFLICT, "HOLD_EXPIRED", () -> serviceAt(HOLD_UNTIL).pay(NUT, BOOKING_ID));
            verify(walletClient, never()).debit(anyLong(), any(), anyLong(), anyString());
        }
    }
}
