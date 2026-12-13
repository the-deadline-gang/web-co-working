package com.cosync.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.cosync.booking.client.IdentityClient;
import com.cosync.booking.client.WalletClient;
import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.IdentityUnavailableException;
import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.BookingParticipant;
import com.cosync.booking.entity.BookingParticipantId;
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
 * B-09: invite · removeParticipant · leave
 * "ตอนนี้" = 3 ธ.ค. 2026 10:00 เวลาไทย (03:00Z) · ใบจองหลักเริ่ม 10 ธ.ค. 14:00 ไทย (07:00Z)
 * ตัวละคร: NUT = เจ้าของ · MINT = ผู้ร่วม/ผู้ถูกเชิญ · POR = ผู้ถูกเชิญอีกคน · STRANGER = คนนอก
 */
@ExtendWith(MockitoExtension.class)
class BookingServiceParticipantTest {

    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final Instant START = Instant.parse("2026-12-10T07:00:00Z");
    private static final Instant END = Instant.parse("2026-12-10T09:00:00Z");

    private static final Long BOOKING_ID = 192L;
    private static final Long NUT = 12L;
    private static final Long MINT = 45L;
    private static final Long POR = 78L;
    private static final Long STRANGER = 99L;

    private static final String EMAIL = "mint@example.com";

    private static final UserSummary MINT_SUMMARY = new UserSummary(MINT, "U-000045", "มินท์", "สุขใจ");
    private static final UserSummary NUT_SUMMARY = new UserSummary(NUT, "U-000012", "ณัฐ", "ใจดี");

    @Mock ResourceRepository resourceRepo;
    @Mock BookingSettingRepository settingRepo;
    @Mock ServiceRateRepository rateRepo;
    @Mock BookingRepository bookingRepo;
    @Mock BookingParticipantRepository participantRepo;
    @Mock IdentityClient identityClient;
    @Mock WalletClient walletClient;

    BookingService service;

    Resource room4;      // ห้องจุ 4 → เชิญได้ 3 คน
    Resource room6;      // ห้องจุ 6 → เชิญได้ 5 คน
    Resource dayPass;

    @BeforeEach
    void setUp() {
        service = new BookingService(resourceRepo, settingRepo, rateRepo, Clock.fixed(NOW, ZoneOffset.UTC),
                bookingRepo, participantRepo, identityClient, walletClient);

        room4 = withId(Resource.bookable(new Zone("B"), "B-ROOM-01", ServiceType.MEETING, 4, null, null), 6L);
        room6 = withId(Resource.bookable(new Zone("B"), "B-ROOM-02", ServiceType.MEETING, 6, null, null), 7L);
        dayPass = withId(Resource.dayPass(new Zone("A"), "A-DAYPASS", 40, 40, null, null), 1L);

        lenient().when(participantRepo.save(any(BookingParticipant.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    // ---------------------------------------------------------------- helpers

    private static <T> T withId(T entity, Long id) {
        ReflectionTestUtils.setField(entity, "id", id);
        return entity;
    }

    /** ใบจองของ NUT ที่จ่ายแล้ว (CONFIRMED) เริ่ม 10 ธ.ค. */
    private Booking confirmed(Resource resource) {
        return confirmed(resource, START, END);
    }

    private Booking confirmed(Resource resource, Instant start, Instant end) {
        Booking b = withId(Booking.hold(NUT, resource, start, end, new BigDecimal("240.00"), NOW, 10), BOOKING_ID);
        b.confirm(NOW);
        return b;
    }

    private Booking pending(Resource resource) {
        return withId(Booking.hold(NUT, resource, START, END, new BigDecimal("240.00"), NOW, 10), BOOKING_ID);
    }

    /** ใบจองที่ถูกยกเลิกไปแล้ว: PENDING → EXPIRED */
    private Booking expired(Resource resource) {
        Booking b = pending(resource);
        b.expire();
        return b;
    }

    private void bookingExists(Booking b) {
        when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(b));
    }

    /** แถวผู้ร่วมที่ยังอยู่ */
    private BookingParticipant activeRow(Booking b, Long userId) {
        BookingParticipant p = new BookingParticipant(b, userId, NOW.minusSeconds(3600));
        when(participantRepo.findById(new BookingParticipantId(BOOKING_ID, userId))).thenReturn(Optional.of(p));
        return p;
    }

    /** แถวผู้ร่วมที่ออกไปแล้ว */
    private BookingParticipant leftRow(Booking b, Long userId) {
        BookingParticipant p = new BookingParticipant(b, userId, NOW.minusSeconds(3600));
        p.leave(NOW.minusSeconds(60));
        when(participantRepo.findById(new BookingParticipantId(BOOKING_ID, userId))).thenReturn(Optional.of(p));
        return p;
    }

    private void noRow(Long userId) {
        when(participantRepo.findById(new BookingParticipantId(BOOKING_ID, userId))).thenReturn(Optional.empty());
    }

    private static void assertApi(HttpStatus status, String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }

    // ================================================================ invite

    @Nested
    @DisplayName("invite")
    class Invite {

        @Test
        @DisplayName("TC-BKP-01 เจ้าของเชิญมินท์เข้าห้องที่จ่ายแล้ว → บันทึกแถวใหม่ · คืนชื่อ · invitedAt = ตอนนี้ · checkedIn = false")
        void ok() {
            bookingExists(confirmed(room4));
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            noRow(MINT);
            when(participantRepo.countByBookingAndLeftAtIsNull(any())).thenReturn(0L);

            BookingResponse.ParticipantInfo r = service.invite(NUT, BOOKING_ID, EMAIL);

            assertThat(r.user()).isEqualTo(MINT_SUMMARY);
            assertThat(r.invitedAt()).isEqualTo(NOW);
            assertThat(r.checkedIn()).isFalse();

            ArgumentCaptor<BookingParticipant> saved = ArgumentCaptor.forClass(BookingParticipant.class);
            verify(participantRepo).save(saved.capture());
            assertThat(saved.getValue().getUserId()).isEqualTo(MINT);
            assertThat(saved.getValue().isActive()).isTrue();
        }

        @Test
        @DisplayName("TC-BKP-02 ไม่มีใบจองนี้ → 404 BOOKING_NOT_FOUND · ไม่ถาม identity")
        void bookingMissing() {
            when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.empty());

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verifyNoInteractions(identityClient);
            verify(participantRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKP-03 คนนอกเชิญ → 404 (เหมือนไม่มีใบจอง ไม่บอกว่ามีอยู่จริง)")
        void stranger() {
            bookingExists(confirmed(room4));
            noRow(STRANGER);

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.invite(STRANGER, BOOKING_ID, EMAIL));
            verifyNoInteractions(identityClient);
        }

        @Test
        @DisplayName("TC-BKP-04 ผู้ร่วมที่ยังอยู่พยายามเชิญ → 403 NOT_BOOKING_OWNER")
        void participantIsNotOwner() {
            Booking b = confirmed(room4);
            bookingExists(b);
            activeRow(b, MINT);

            assertApi(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", () -> service.invite(MINT, BOOKING_ID, "x@example.com"));
            verifyNoInteractions(identityClient);
        }

        @Test
        @DisplayName("TC-BKP-05 ผู้ร่วมที่ออกไปแล้วพยายามเชิญ → 404 ไม่ใช่ 403 (ถือเป็นคนนอก)")
        void leftParticipantIsStranger() {
            Booking b = confirmed(room4);
            bookingExists(b);
            leftRow(b, MINT);

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.invite(MINT, BOOKING_ID, "x@example.com"));
        }

        @Test
        @DisplayName("TC-BKP-06 ไม่ใช่การจองห้อง (Day Pass) → 409 PARTICIPANTS_NOT_ALLOWED · ไม่ถาม identity")
        void notARoom() {
            bookingExists(confirmed(dayPass));

            assertApi(HttpStatus.CONFLICT, "PARTICIPANTS_NOT_ALLOWED", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verifyNoInteractions(identityClient);
        }

        @Test
        @DisplayName("TC-BKP-07 ยังไม่จ่ายเงิน (PENDING_PAYMENT) → 409 BOOKING_NOT_PAID")
        void notPaid() {
            bookingExists(pending(room4));

            assertApi(HttpStatus.CONFLICT, "BOOKING_NOT_PAID", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verifyNoInteractions(identityClient);
        }

        @Test
        @DisplayName("TC-BKP-08 ใบจองจบไปแล้ว (EXPIRED) → 409 INVALID_STATE")
        void notActive() {
            Booking b = expired(room4);
            assertThat(b.getStatus()).isEqualTo(BookingStatus.EXPIRED);
            bookingExists(b);

            assertApi(HttpStatus.CONFLICT, "INVALID_STATE", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verifyNoInteractions(identityClient);
        }

        @Test
        @DisplayName("TC-BKP-09 ถึงเวลาเริ่มพอดี (now = startAt) → 409 BOOKING_STARTED")
        void startedExactly() {
            bookingExists(confirmed(room4, NOW, NOW.plusSeconds(7200)));

            assertApi(HttpStatus.CONFLICT, "BOOKING_STARTED", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verifyNoInteractions(identityClient);
        }

        @Test
        @DisplayName("TC-BKP-10 เริ่มไปแล้ว 1 ชั่วโมง → 409 BOOKING_STARTED")
        void startedLongAgo() {
            bookingExists(confirmed(room4, NOW.minusSeconds(3600), NOW.plusSeconds(3600)));

            assertApi(HttpStatus.CONFLICT, "BOOKING_STARTED", () -> service.invite(NUT, BOOKING_ID, EMAIL));
        }

        @Test
        @DisplayName("TC-BKP-11 อีก 1 วินาทีจะเริ่ม → ยังเชิญได้ (ขอบ [startAt, endAt))")
        void oneSecondBeforeStart() {
            bookingExists(confirmed(room4, NOW.plusSeconds(1), NOW.plusSeconds(7200)));
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            noRow(MINT);
            when(participantRepo.countByBookingAndLeftAtIsNull(any())).thenReturn(0L);

            assertThat(service.invite(NUT, BOOKING_ID, EMAIL).user()).isEqualTo(MINT_SUMMARY);
        }

        @Test
        @DisplayName("TC-BKP-12 อีเมลยังไม่มีบัญชี → 404 USER_NOT_FOUND ส่งต่อจาก identity · ไม่บันทึก")
        void emailNotFound() {
            bookingExists(confirmed(room4));
            when(identityClient.findByEmail(EMAIL))
                    .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "ไม่พบผู้ใช้"));

            assertApi(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verify(participantRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKP-13 identity ล่ม → IdentityUnavailableException (handler → 503) · ไม่บันทึก")
        void identityDown() {
            bookingExists(confirmed(room4));
            when(identityClient.findByEmail(EMAIL)).thenThrow(new IdentityUnavailableException());

            assertThatThrownBy(() -> service.invite(NUT, BOOKING_ID, EMAIL))
                    .isInstanceOf(IdentityUnavailableException.class);
            verify(participantRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKP-14 เชิญอีเมลตัวเอง → 409 CANNOT_INVITE_SELF · ไม่บันทึก")
        void inviteSelf() {
            bookingExists(confirmed(room4));
            when(identityClient.findByEmail("nut@example.com")).thenReturn(NUT_SUMMARY);

            assertApi(HttpStatus.CONFLICT, "CANNOT_INVITE_SELF", () -> service.invite(NUT, BOOKING_ID, "nut@example.com"));
            verify(participantRepo, never()).save(any());
            verify(participantRepo, never()).countByBookingAndLeftAtIsNull(any());
        }

        @Test
        @DisplayName("TC-BKP-15 เชิญคนที่ยังเป็นผู้ร่วมอยู่ → 409 ALREADY_PARTICIPANT · ไม่บันทึก")
        void alreadyParticipant() {
            Booking b = confirmed(room4);
            bookingExists(b);
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            activeRow(b, MINT);

            assertApi(HttpStatus.CONFLICT, "ALREADY_PARTICIPANT", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verify(participantRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKP-16 ห้องจุ 6 มีผู้ร่วมแล้ว 4 → เชิญคนที่ 5 ผ่าน")
        void capacityFifthOk() {
            bookingExists(confirmed(room6));
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            noRow(MINT);
            when(participantRepo.countByBookingAndLeftAtIsNull(any())).thenReturn(4L);

            assertThat(service.invite(NUT, BOOKING_ID, EMAIL).user()).isEqualTo(MINT_SUMMARY);
            verify(participantRepo).save(any(BookingParticipant.class));
        }

        @Test
        @DisplayName("TC-BKP-17 ห้องจุ 6 มีผู้ร่วมแล้ว 5 (เจ้าของ + 5 = เต็ม) → คนที่ 6 ได้ 409 CAPACITY_FULL")
        void capacitySixthFull() {
            bookingExists(confirmed(room6));
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            noRow(MINT);
            when(participantRepo.countByBookingAndLeftAtIsNull(any())).thenReturn(5L);

            assertApi(HttpStatus.CONFLICT, "CAPACITY_FULL", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verify(participantRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKP-18 ห้องเต็มแล้วเชิญคนที่อยู่อยู่ → ได้ ALREADY_PARTICIPANT ไม่ใช่ CAPACITY_FULL (เช็คก่อน)")
        void alreadyBeatsCapacity() {
            Booking b = confirmed(room6);
            bookingExists(b);
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            activeRow(b, MINT);

            assertApi(HttpStatus.CONFLICT, "ALREADY_PARTICIPANT", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            verify(participantRepo, never()).countByBookingAndLeftAtIsNull(any());
        }

        @Test
        @DisplayName("TC-BKP-19 เชิญคนที่เคยออกไปแล้วกลับมา → ล้าง leftAt · invitedAt = ตอนนี้ · ไม่สร้างแถวใหม่")
        void rejoin() {
            Booking b = confirmed(room4);
            bookingExists(b);
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            BookingParticipant row = leftRow(b, MINT);
            when(participantRepo.countByBookingAndLeftAtIsNull(any())).thenReturn(0L);

            BookingResponse.ParticipantInfo r = service.invite(NUT, BOOKING_ID, EMAIL);

            assertThat(row.isActive()).isTrue();
            assertThat(row.getInvitedAt()).isEqualTo(NOW);
            assertThat(r.invitedAt()).isEqualTo(NOW);
            verify(participantRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKP-20 เชิญคนที่เคยออกกลับมาตอนห้องเต็ม → 409 CAPACITY_FULL · leftAt ยังอยู่")
        void rejoinWhenFull() {
            Booking b = confirmed(room6);
            bookingExists(b);
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            BookingParticipant row = leftRow(b, MINT);
            when(participantRepo.countByBookingAndLeftAtIsNull(any())).thenReturn(5L);

            assertApi(HttpStatus.CONFLICT, "CAPACITY_FULL", () -> service.invite(NUT, BOOKING_ID, EMAIL));
            assertThat(row.isActive()).isFalse();
        }
    }

    // ================================================================ removeParticipant

    @Nested
    @DisplayName("removeParticipant")
    class Remove {

        @Test
        @DisplayName("TC-BKP-21 เจ้าของลบมินท์ก่อนเริ่ม → ตั้ง leftAt = ตอนนี้ (ไม่ลบแถว)")
        void ok() {
            Booking b = confirmed(room4);
            bookingExists(b);
            BookingParticipant row = activeRow(b, MINT);

            service.removeParticipant(NUT, BOOKING_ID, MINT);

            assertThat(row.isActive()).isFalse();
            assertThat(row.getLeftAt()).isEqualTo(NOW);
        }

        @Test
        @DisplayName("TC-BKP-22 ไม่มีใบจอง → 404 BOOKING_NOT_FOUND")
        void bookingMissing() {
            when(bookingRepo.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.empty());

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.removeParticipant(NUT, BOOKING_ID, MINT));
        }

        @Test
        @DisplayName("TC-BKP-23 คนนอกลบ → 404")
        void stranger() {
            bookingExists(confirmed(room4));
            noRow(STRANGER);

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND",
                    () -> service.removeParticipant(STRANGER, BOOKING_ID, MINT));
        }

        @Test
        @DisplayName("TC-BKP-24 ผู้ร่วมลบกันเอง → 403 NOT_BOOKING_OWNER · เป้าหมายยังอยู่")
        void participantCannotRemove() {
            Booking b = confirmed(room4);
            bookingExists(b);
            activeRow(b, MINT);
            // POR ไม่ถูกเรียกหา เพราะ 403 ตัดจบก่อนถึงขั้นหาเป้าหมาย

            assertApi(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", () -> service.removeParticipant(MINT, BOOKING_ID, POR));
        }

        @Test
        @DisplayName("TC-BKP-25 ถึงเวลาเริ่มแล้ว → 409 BOOKING_STARTED · มินท์ยังอยู่ในรายชื่อ")
        void started() {
            Booking b = confirmed(room4, NOW, NOW.plusSeconds(7200));
            bookingExists(b);

            assertApi(HttpStatus.CONFLICT, "BOOKING_STARTED", () -> service.removeParticipant(NUT, BOOKING_ID, MINT));
            verify(participantRepo, never()).findById(new BookingParticipantId(BOOKING_ID, MINT));
        }

        @Test
        @DisplayName("TC-BKP-26 ลบคนที่ไม่ได้เป็นผู้ร่วม → 404 PARTICIPANT_NOT_FOUND")
        void targetNotParticipant() {
            bookingExists(confirmed(room4));
            noRow(MINT);

            assertApi(HttpStatus.NOT_FOUND, "PARTICIPANT_NOT_FOUND", () -> service.removeParticipant(NUT, BOOKING_ID, MINT));
        }

        @Test
        @DisplayName("TC-BKP-27 ลบคนที่ออกไปแล้ว → 404 PARTICIPANT_NOT_FOUND (ไม่ใช่ 500 จาก IllegalStateException)")
        void targetAlreadyLeft() {
            Booking b = confirmed(room4);
            bookingExists(b);
            leftRow(b, MINT);

            assertApi(HttpStatus.NOT_FOUND, "PARTICIPANT_NOT_FOUND", () -> service.removeParticipant(NUT, BOOKING_ID, MINT));
        }

        @Test
        @DisplayName("TC-BKP-28 ลบแล้วเชิญกลับได้ (leftAt ถูกล้าง) → ผู้ร่วมกลับมาเป็น active")
        void removeThenInviteAgain() {
            Booking b = confirmed(room4);
            bookingExists(b);
            BookingParticipant row = activeRow(b, MINT);
            when(identityClient.findByEmail(EMAIL)).thenReturn(MINT_SUMMARY);
            when(participantRepo.countByBookingAndLeftAtIsNull(any())).thenReturn(0L);

            service.removeParticipant(NUT, BOOKING_ID, MINT);
            assertThat(row.isActive()).isFalse();

            service.invite(NUT, BOOKING_ID, EMAIL);
            assertThat(row.isActive()).isTrue();
        }
    }

    // ================================================================ leave

    @Nested
    @DisplayName("leave")
    class Leave {

        @Test
        @DisplayName("TC-BKP-29 ผู้ร่วมกดออก → ตั้ง leftAt = ตอนนี้ · ไม่ต้องโหลดใบจอง")
        void ok() {
            BookingParticipant row = activeRow(confirmed(room4), MINT);

            service.leave(MINT, BOOKING_ID);

            assertThat(row.isActive()).isFalse();
            assertThat(row.getLeftAt()).isEqualTo(NOW);
            verifyNoInteractions(bookingRepo);
        }

        @Test
        @DisplayName("TC-BKP-30 ออกได้แม้ใบจองเริ่มไปแล้ว (ไม่เพิ่มสิทธิ์ให้ใคร จึงไม่เช็คเวลา)")
        void afterStart() {
            Booking started = confirmed(room4, NOW.minusSeconds(3600), NOW.plusSeconds(3600));
            BookingParticipant row = activeRow(started, MINT);

            service.leave(MINT, BOOKING_ID);

            assertThat(row.isActive()).isFalse();
        }

        @Test
        @DisplayName("TC-BKP-31 เจ้าของกดออก → 404 (เจ้าของไม่มีแถวใน booking_participant)")
        void ownerCannotLeave() {
            noRow(NUT);

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.leave(NUT, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKP-32 คนนอกกดออก → 404")
        void stranger() {
            noRow(STRANGER);

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.leave(STRANGER, BOOKING_ID));
        }

        @Test
        @DisplayName("TC-BKP-33 กดออกซ้ำรอบสอง → 404 ไม่ใช่ 500 (leftAt เดิมไม่ถูกเขียนทับ)")
        void leaveTwice() {
            Booking b = confirmed(room4);
            BookingParticipant row = leftRow(b, MINT);
            Instant firstLeftAt = row.getLeftAt();

            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.leave(MINT, BOOKING_ID));
            assertThat(row.getLeftAt()).isEqualTo(firstLeftAt);
        }
    }
}
