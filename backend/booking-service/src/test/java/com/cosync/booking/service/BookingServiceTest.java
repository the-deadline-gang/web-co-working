package com.cosync.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.cosync.booking.client.IdentityClient;
import com.cosync.booking.client.WalletClient;
import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.IdentityUnavailableException;
import com.cosync.booking.dto.booking.BookingPage;
import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.booking.CreateBookingRequest;
import com.cosync.booking.dto.setting.BookingSettingsRequest;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.BookingParticipant;
import com.cosync.booking.entity.BookingSetting;
import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.ServiceRate;
import com.cosync.booking.entity.Zone;
import com.cosync.booking.entity.enumtype.BookingStatus;
import com.cosync.booking.entity.enumtype.RateUnit;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.repository.BookingParticipantRepository;
import com.cosync.booking.repository.BookingRepository;
import com.cosync.booking.repository.BookingSettingRepository;
import com.cosync.booking.repository.ResourceRepository;
import com.cosync.booking.repository.ServiceRateRepository;

/**
 * B-06: create (ล็อก → กฎเวลา → ราคา → ซ้อน/โควตา → hold) และ get (สิทธิ์ดู · ชื่อจาก identity)
 * "ตอนนี้" = 3 ธ.ค. 2026 10:00 เวลาไทย · ค่าตั้งตาม seed V2
 */
@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");     // 10:00 ไทย
    private static final Long NUT = 12L;
    private static final Long MINT = 45L;
    private static final Long POR = 78L;
    private static final Long STRANGER = 99L;

    @Mock ResourceRepository resourceRepo;
    @Mock BookingSettingRepository settingRepo;
    @Mock ServiceRateRepository rateRepo;
    @Mock BookingRepository bookingRepo;
    @Mock BookingParticipantRepository participantRepo;
    @Mock IdentityClient identityClient;
    @Mock WalletClient walletClient;

    BookingService service;

    Resource room;       // B-ROOM-01 MEETING id 6
    Resource dayPass;    // A-DAYPASS quota 40 id 1

    @BeforeEach
    void setUp() throws Exception {
        service = new BookingService(resourceRepo, settingRepo, rateRepo, Clock.fixed(NOW, ZoneOffset.UTC),
                bookingRepo, participantRepo, identityClient, walletClient);

        room = withId(Resource.bookable(new Zone("B"), "B-ROOM-01", ServiceType.MEETING, 4, null, null), 6L);
        dayPass = withId(Resource.dayPass(new Zone("A"), "A-DAYPASS", 40, 40, null, null), 1L);

        lenient().when(settingRepo.findById(BookingSetting.SINGLETON_ID)).thenReturn(Optional.of(seedSetting()));
        lenient().when(rateRepo.findById(ServiceType.MEETING)).thenReturn(Optional.of(rate(ServiceType.MEETING, "120.00", "0")));
        lenient().when(rateRepo.findById(ServiceType.DAY_PASS)).thenReturn(Optional.of(rate(ServiceType.DAY_PASS, "250.00", "0")));
        lenient().when(bookingRepo.save(any(Booking.class))).thenAnswer(inv -> withId(inv.getArgument(0), 192L));
    }

    // ---------------------------------------------------------------- helpers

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

    private static ServiceRate rate(ServiceType type, String rate, String discount) {
        RateUnit unit = type == ServiceType.DAY_PASS ? RateUnit.DAY : RateUnit.HOUR;
        return new ServiceRate(type, type.name(), new BigDecimal(rate), unit, new BigDecimal(discount));
    }

    /** เวลาไทยของวันใน ธ.ค. 2026 */
    private static OffsetDateTime th(int day, int hour, int minute) {
        return OffsetDateTime.of(2026, 12, day, hour, minute, 0, 0, ZoneOffset.ofHours(7));
    }

    private static OffsetDateTime th(int day, int hour) {
        return th(day, hour, 0);
    }

    private static CreateBookingRequest req(Long resourceId, OffsetDateTime start, OffsetDateTime end) {
        return new CreateBookingRequest(resourceId, start, end);
    }

    private static void assertApi(HttpStatus status, String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }

    private Booking savedBooking() {
        ArgumentCaptor<Booking> captor = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo).save(captor.capture());
        return captor.getValue();
    }

    // ================================================================ create

    @Nested
    @DisplayName("create")
    class Create {

        @Test
        @DisplayName("TC-BKS-01 ห้องประชุม 10 ธ.ค. 14–16 → PENDING_PAYMENT ราคา 240.00 · holdUntil = ตอนนี้ + 10 นาที · คืน id")
        void meeting_ok() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));

            Long id = service.create(NUT, req(6L, th(10, 14), th(10, 16)));

            assertThat(id).isEqualTo(192L);
            Booking b = savedBooking();
            assertThat(b.getUserId()).isEqualTo(NUT);
            assertThat(b.getResource()).isSameAs(room);
            assertThat(b.getStartAt()).isEqualTo(Instant.parse("2026-12-10T07:00:00Z"));
            assertThat(b.getEndAt()).isEqualTo(Instant.parse("2026-12-10T09:00:00Z"));
            assertThat(b.getPrice()).isEqualByComparingTo("240.00");
            assertThat(b.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
            assertThat(b.getHoldUntil()).isEqualTo(NOW.plusSeconds(600));
        }

        @Test
        @DisplayName("TC-BKS-02 ใช้ findByIdForUpdate (ล็อกแถว BR-15) ไม่ใช่ findById ธรรมดา")
        void locksResource() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));

            service.create(NUT, req(6L, th(10, 14), th(10, 16)));

            verify(resourceRepo).findByIdForUpdate(6L);
            verify(resourceRepo, never()).findById(anyLong());
        }

        @Test
        @DisplayName("TC-BKS-03 ส่งเวลาเป็น UTC (Z) จุดเวลาเดียวกัน → ผลเหมือนกัน")
        void acceptsAnyOffset() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));

            service.create(NUT, req(6L, OffsetDateTime.parse("2026-12-10T07:00:00Z"),
                    OffsetDateTime.parse("2026-12-10T09:00:00Z")));

            assertThat(savedBooking().getStartAt()).isEqualTo(Instant.parse("2026-12-10T07:00:00Z"));
        }

        @Test
        @DisplayName("TC-BKS-04 ส่วนลด 10% → 216.00")
        void discount() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));
            when(rateRepo.findById(ServiceType.MEETING)).thenReturn(Optional.of(rate(ServiceType.MEETING, "120.00", "10")));

            service.create(NUT, req(6L, th(10, 14), th(10, 16)));

            assertThat(savedBooking().getPrice()).isEqualByComparingTo("216.00");
        }

        @Test
        @DisplayName("TC-BKS-05 ห้องถูกจองซ้อน → 409 SLOT_TAKEN ไม่บันทึก · query ด้วยเวลาไทยที่แปลงแล้วและ now จาก Clock")
        void slotTaken() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));
            when(bookingRepo.existsOverlap(room, Instant.parse("2026-12-10T07:00:00Z"),
                    Instant.parse("2026-12-10T09:00:00Z"), NOW)).thenReturn(true);

            assertApi(HttpStatus.CONFLICT, "SLOT_TAKEN", () -> service.create(NUT, req(6L, th(10, 14), th(10, 16))));
            verify(bookingRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKS-06 ห้องประชุมไม่นับโควตา (quota ของห้องเป็น null ต้องไม่ NPE)")
        void roomDoesNotCountQuota() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));

            service.create(NUT, req(6L, th(10, 14), th(10, 16)));

            verify(bookingRepo, never()).countActive(any(), any(), any(), any());
        }

        @Test
        @DisplayName("TC-BKS-07 resource ไม่มี / ปิดใช้งาน → 404 RESOURCE_NOT_FOUND ไม่บันทึก")
        void resourceNotFoundOrInactive() {
            when(resourceRepo.findByIdForUpdate(99L)).thenReturn(Optional.empty());
            assertApi(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", () -> service.create(NUT, req(99L, th(10, 14), th(10, 16))));

            room.update(room.getZone(), "B-ROOM-01", ServiceType.MEETING, 4, null, null, null, false);
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));
            assertApi(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", () -> service.create(NUT, req(6L, th(10, 14), th(10, 16))));

            verify(bookingRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKS-08 ประเภทยังไม่ตั้งราคา → 404 RESOURCE_NOT_FOUND")
        void noRate() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));
            when(rateRepo.findById(ServiceType.MEETING)).thenReturn(Optional.empty());

            assertApi(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", () -> service.create(NUT, req(6L, th(10, 14), th(10, 16))));
            verify(bookingRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKS-09 ผิดกฎเวลา → 400 พร้อม code ของกฎ (ไม่ใช่ VALIDATION_FAILED) และไม่เช็คซ้อน / ไม่บันทึก")
        void ruleViolations() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));

            assertApi(HttpStatus.BAD_REQUEST, "OUTSIDE_OPENING_HOURS", () -> service.create(NUT, req(6L, th(10, 21), th(10, 23))));
            assertApi(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE", () -> service.create(NUT, req(6L, th(10, 14, 30), th(10, 16))));
            assertApi(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE", () -> service.create(NUT, req(6L, th(10, 14), th(10, 14))));
            assertApi(HttpStatus.BAD_REQUEST, "DATE_IN_PAST", () -> service.create(NUT, req(6L, th(3, 9), th(3, 11))));
            assertApi(HttpStatus.BAD_REQUEST, "BOOK_AHEAD_LIMIT",
                    () -> service.create(NUT, req(6L, OffsetDateTime.parse("2027-01-03T08:00:00+07:00"),
                            OffsetDateTime.parse("2027-01-03T09:00:00+07:00"))));

            verify(bookingRepo, never()).existsOverlap(any(), any(), any(), any());
            verify(bookingRepo, never()).save(any());
        }

        @Test
        @DisplayName("TC-BKS-10 Day Pass: เวลาที่ส่งมาไม่สน ใช้ 08:00–22:00 ของวันนั้น (BR-20) · ราคาเหมาวัน 250.00 · นับโควตาไม่เช็คซ้อน")
        void dayPass_ok() {
            when(resourceRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(dayPass));

            service.create(NUT, req(1L, th(10, 14), th(10, 16)));

            Booking b = savedBooking();
            assertThat(b.getStartAt()).isEqualTo(Instant.parse("2026-12-10T01:00:00Z"));
            assertThat(b.getEndAt()).isEqualTo(Instant.parse("2026-12-10T15:00:00Z"));
            assertThat(b.getPrice()).isEqualByComparingTo("250.00");
            verify(bookingRepo).countActive(dayPass, b.getStartAt(), b.getEndAt(), NOW);
            verify(bookingRepo, never()).existsOverlap(any(), any(), any(), any());
        }

        @Test
        @DisplayName("TC-BKS-11 Day Pass ขายไป 39 → คนที่ 40 จองได้ · ขายไป 40 → คนที่ 41 ได้ 409 DAY_PASS_SOLD_OUT")
        void dayPass_quota() {
            when(resourceRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(dayPass));

            when(bookingRepo.countActive(eq(dayPass), any(), any(), any())).thenReturn(39L);
            assertThat(service.create(NUT, req(1L, th(10, 8), th(10, 22)))).isEqualTo(192L);

            when(bookingRepo.countActive(eq(dayPass), any(), any(), any())).thenReturn(40L);
            assertApi(HttpStatus.CONFLICT, "DAY_PASS_SOLD_OUT", () -> service.create(MINT, req(1L, th(10, 8), th(10, 22))));
        }

        @Test
        @DisplayName("TC-BKS-12 Day Pass ของวันนี้ ตอน 10:00 (เลยเวลาเปิด) → จองได้ เหมือนที่ /availability แสดง")
        void dayPass_today() {
            when(resourceRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(dayPass));

            assertThat(service.create(NUT, req(1L, th(3, 10), th(3, 11)))).isEqualTo(192L);
        }

        @Test
        @DisplayName("TC-BKS-13 Day Pass ของเมื่อวาน → 400 DATE_IN_PAST")
        void dayPass_yesterday() {
            when(resourceRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(dayPass));

            assertApi(HttpStatus.BAD_REQUEST, "DATE_IN_PAST", () -> service.create(NUT, req(1L, th(2, 8), th(2, 22))));
        }

        @Test
        @DisplayName("TC-BKS-14 create ไม่เรียก identity (ไม่ถือล็อกระหว่างรอ service อื่น)")
        void createDoesNotCallIdentity() {
            when(resourceRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(room));

            service.create(NUT, req(6L, th(10, 14), th(10, 16)));

            verifyNoInteractions(identityClient);
        }
    }

    // ================================================================ get

    @Nested
    @DisplayName("get")
    class Get {

        Booking booking;
        BookingParticipant mint;
        BookingParticipant por;     // ออกไปแล้ว

        @BeforeEach
        void setUp() {
            booking = withId(Booking.hold(NUT, room, Instant.parse("2026-12-10T07:00:00Z"),
                    Instant.parse("2026-12-10T09:00:00Z"), new BigDecimal("240.00"), NOW, 10), 192L);
            mint = new BookingParticipant(booking, MINT, NOW);
            por = new BookingParticipant(booking, POR, NOW);
            por.leave(NOW.plusSeconds(60));

            lenient().when(bookingRepo.findById(192L)).thenReturn(Optional.of(booking));
            lenient().when(participantRepo.findByBooking(booking)).thenReturn(List.of(mint, por));
            lenient().when(identityClient.findUsers(any())).thenReturn(Map.of(
                    NUT, new UserSummary(NUT, "U-000012", "ณัฐ", "ใจดี"),
                    MINT, new UserSummary(MINT, "U-000045", "มินท์", "สุขใจ")));
        }

        @Test
        @DisplayName("TC-BKS-20 เจ้าของดู → OWNER · ชื่อเจ้าของ · ผู้ร่วมเฉพาะคนที่ยังอยู่ · BK-000192")
        void owner() {
            BookingResponse r = service.get(NUT, 192L);

            assertThat(r.bookingId()).isEqualTo(192L);
            assertThat(r.displayId()).isEqualTo("BK-000192");
            assertThat(r.myRole()).isEqualTo(BookingResponse.Role.OWNER);
            assertThat(r.owner().firstName()).isEqualTo("ณัฐ");
            assertThat(r.resource().code()).isEqualTo("B-ROOM-01");
            assertThat(r.participants()).extracting(p -> p.user().userId()).containsExactly(MINT);
            assertThat(r.status()).isEqualTo(BookingStatus.PENDING_PAYMENT);
            assertThat(r.holdUntil()).isEqualTo(NOW.plusSeconds(600));
        }

        @Test
        @DisplayName("TC-BKS-21 ขอชื่อจาก identity ครั้งเดียว เฉพาะเจ้าของ + ผู้ร่วมที่ยังอยู่ (ไม่รวมคนที่ออกแล้ว)")
        void asksIdentityOnceForActivePeople() {
            service.get(NUT, 192L);

            verify(identityClient).findUsers(Set.of(NUT, MINT));
        }

        @Test
        @DisplayName("TC-BKS-22 ผู้ร่วมที่ยังอยู่ดู → PARTICIPANT")
        void activeParticipant() {
            assertThat(service.get(MINT, 192L).myRole()).isEqualTo(BookingResponse.Role.PARTICIPANT);
        }

        @Test
        @DisplayName("TC-BKS-23 คนนอก / ผู้ร่วมที่ออกไปแล้ว → 404 BOOKING_NOT_FOUND ไม่เรียก identity")
        void strangerAndLeftParticipant() {
            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.get(STRANGER, 192L));
            assertApi(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", () -> service.get(POR, 192L));
            verifyNoInteractions(identityClient);
        }

        @Test
        @DisplayName("TC-BKS-24 ไม่มีเลขนี้ กับ ไม่ใช่ของคุณ → code และข้อความเหมือนกันทุกตัวอักษร (ไม่รั่วว่ามีอยู่)")
        void sameErrorForMissingAndForbidden() {
            when(bookingRepo.findById(999L)).thenReturn(Optional.empty());

            ApiException missing = catchApi(() -> service.get(NUT, 999L));
            ApiException notYours = catchApi(() -> service.get(STRANGER, 192L));

            assertThat(missing.getStatus()).isEqualTo(notYours.getStatus());
            assertThat(missing.getCode()).isEqualTo(notYours.getCode());
            assertThat(missing.getMessage()).isEqualTo(notYours.getMessage());
        }

        @Test
        @DisplayName("TC-BKS-25 PENDING ที่เลย holdUntil แล้ว (job ยังไม่มา) → แสดงเป็น EXPIRED · holdUntil เป็น null")
        void expiredHoldShownAsExpired() {
            Booking old = withId(Booking.hold(NUT, room, Instant.parse("2026-12-10T07:00:00Z"),
                    Instant.parse("2026-12-10T09:00:00Z"), new BigDecimal("240.00"), NOW.minusSeconds(3600), 10), 193L);
            when(bookingRepo.findById(193L)).thenReturn(Optional.of(old));
            when(participantRepo.findByBooking(old)).thenReturn(List.of());

            BookingResponse r = service.get(NUT, 193L);

            assertThat(r.status()).isEqualTo(BookingStatus.EXPIRED);
            assertThat(r.holdUntil()).isNull();
        }

        @Test
        @DisplayName("TC-BKS-26 identity ล่ม → IdentityUnavailableException ส่งต่อออกไป (handler แปลงเป็น 503)")
        void identityDown() {
            when(identityClient.findUsers(any())).thenThrow(new IdentityUnavailableException());

            assertThatThrownBy(() -> service.get(NUT, 192L)).isInstanceOf(IdentityUnavailableException.class);
        }

        @Test
        @DisplayName("TC-BKS-27 identity ไม่พบชื่อเจ้าของ (บัญชีถูกลบ) → owner เป็น null ไม่พัง")
        void ownerMissingFromIdentity() {
            when(identityClient.findUsers(any())).thenReturn(Map.of());

            assertThat(service.get(NUT, 192L).owner()).isNull();
        }

        private ApiException catchApi(ThrowingCallable call) {
            try {
                call.call();
            } catch (ApiException e) {
                return e;
            } catch (Throwable t) {
                throw new AssertionError(t);
            }
            throw new AssertionError("ต้อง throw ApiException");
        }
    }

    // ================================================================ myBookings

    @Nested
    @DisplayName("myBookings")
    class MyBookings {

        Booking nutsRoom;       // ณัฐเป็นเจ้าของ มีมินท์เป็นผู้ร่วม
        Booking porsRoom;       // ปอเป็นเจ้าของ ณัฐถูกเชิญ
        Booking nutsDesk;       // ณัฐเป็นเจ้าของ ไม่มีผู้ร่วม

        @BeforeEach
        void setUp() {
            nutsRoom = withId(Booking.hold(NUT, room, Instant.parse("2026-12-10T07:00:00Z"),
                    Instant.parse("2026-12-10T09:00:00Z"), new BigDecimal("240.00"), NOW, 10), 201L);
            porsRoom = withId(Booking.hold(POR, room, Instant.parse("2026-12-11T07:00:00Z"),
                    Instant.parse("2026-12-11T09:00:00Z"), new BigDecimal("240.00"), NOW, 10), 202L);
            nutsDesk = withId(Booking.hold(NUT, room, Instant.parse("2026-12-12T07:00:00Z"),
                    Instant.parse("2026-12-12T08:00:00Z"), new BigDecimal("120.00"), NOW, 10), 203L);
        }

        private Page<Booking> page(List<Booking> content, int page, int size, long total) {
            return new PageImpl<>(content, PageRequest.of(page, size), total);
        }

        private Pageable capturedPageable(boolean past) {
            ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
            if (past) {
                verify(bookingRepo).findPast(eq(NUT), eq(NOW), captor.capture());
            } else {
                verify(bookingRepo).findUpcoming(eq(NUT), eq(NOW), captor.capture());
            }
            return captor.getValue();
        }

        @Test
        @DisplayName("TC-BKS-30 upcoming → findUpcoming หน้า/ขนาดตามที่ขอ เรียง startAt ใกล้สุดก่อน (ASC) · now จาก Clock")
        void upcomingSortedAscending() {
            when(bookingRepo.findUpcoming(eq(NUT), eq(NOW), any())).thenReturn(page(List.of(), 1, 10, 0));

            service.myBookings(NUT, "upcoming", 1, 10);

            Pageable p = capturedPageable(false);
            assertThat(p.getPageNumber()).isEqualTo(1);
            assertThat(p.getPageSize()).isEqualTo(10);
            assertThat(p.getSort()).isEqualTo(Sort.by("startAt").ascending());
            verify(bookingRepo, never()).findPast(any(), any(), any());
        }

        @Test
        @DisplayName("TC-BKS-31 past → findPast เรียง startAt ล่าสุดก่อน (DESC)")
        void pastSortedDescending() {
            when(bookingRepo.findPast(eq(NUT), eq(NOW), any())).thenReturn(page(List.of(), 0, 20, 0));

            service.myBookings(NUT, "past", 0, 20);

            assertThat(capturedPageable(true).getSort()).isEqualTo(Sort.by("startAt").descending());
            verify(bookingRepo, never()).findUpcoming(any(), any(), any());
        }

        @Test
        @DisplayName("TC-BKS-32 หน้าว่าง → items ว่าง ไม่ query ผู้ร่วม ไม่เรียก identity")
        void emptyPage() {
            when(bookingRepo.findUpcoming(eq(NUT), eq(NOW), any())).thenReturn(page(List.of(), 0, 20, 0));

            BookingPage r = service.myBookings(NUT, "upcoming", 0, 20);

            assertThat(r.items()).isEmpty();
            assertThat(r.totalItems()).isZero();
            verifyNoInteractions(participantRepo, identityClient);
        }

        @Test
        @DisplayName("TC-BKS-33 หลายใบ: ใบของตัวเอง = OWNER · ใบที่ถูกเชิญ = PARTICIPANT · ผู้ร่วมแยกถูกใบ")
        void rolesAndParticipantsPerBooking() {
            when(bookingRepo.findUpcoming(eq(NUT), eq(NOW), any()))
                    .thenReturn(page(List.of(nutsRoom, porsRoom), 0, 20, 2));
            when(participantRepo.findByBookingIn(List.of(nutsRoom, porsRoom))).thenReturn(List.of(
                    new BookingParticipant(nutsRoom, MINT, NOW),
                    new BookingParticipant(porsRoom, NUT, NOW)));
            when(identityClient.findUsers(any())).thenReturn(Map.of(
                    NUT, new UserSummary(NUT, "U-000012", "ณัฐ", "ใจดี"),
                    MINT, new UserSummary(MINT, "U-000045", "มินท์", "สุขใจ"),
                    POR, new UserSummary(POR, "U-000078", "ปอ", "ศรีสุข")));

            List<BookingResponse> items = service.myBookings(NUT, "upcoming", 0, 20).items();

            assertThat(items).extracting(BookingResponse::bookingId).containsExactly(201L, 202L);
            assertThat(items.get(0).myRole()).isEqualTo(BookingResponse.Role.OWNER);
            assertThat(items.get(0).participants()).extracting(p -> p.user().userId()).containsExactly(MINT);
            assertThat(items.get(1).myRole()).isEqualTo(BookingResponse.Role.PARTICIPANT);
            assertThat(items.get(1).owner().firstName()).isEqualTo("ปอ");
            assertThat(items.get(1).participants()).extracting(p -> p.user().userId()).containsExactly(NUT);
        }

        @Test
        @DisplayName("TC-BKS-34 ทั้งหน้าเรียก identity ครั้งเดียว ด้วยทุกคนไม่ซ้ำ (ณัฐอยู่ 3 ใบ ส่งครั้งเดียว)")
        void identityOncePerPage() {
            when(bookingRepo.findUpcoming(eq(NUT), eq(NOW), any()))
                    .thenReturn(page(List.of(nutsRoom, porsRoom, nutsDesk), 0, 20, 3));
            when(participantRepo.findByBookingIn(any())).thenReturn(List.of(
                    new BookingParticipant(nutsRoom, MINT, NOW),
                    new BookingParticipant(porsRoom, NUT, NOW)));
            when(identityClient.findUsers(any())).thenReturn(Map.of());

            service.myBookings(NUT, "upcoming", 0, 20);

            verify(identityClient).findUsers(Set.of(NUT, MINT, POR));
            verify(participantRepo).findByBookingIn(List.of(nutsRoom, porsRoom, nutsDesk));
        }

        @Test
        @DisplayName("TC-BKS-35 ใบที่ไม่มีผู้ร่วมเลย → participants ว่าง ไม่ NPE")
        void bookingWithoutParticipants() {
            when(bookingRepo.findUpcoming(eq(NUT), eq(NOW), any())).thenReturn(page(List.of(nutsDesk), 0, 20, 1));
            when(participantRepo.findByBookingIn(any())).thenReturn(List.of());
            when(identityClient.findUsers(any())).thenReturn(Map.of());

            List<BookingResponse> items = service.myBookings(NUT, "upcoming", 0, 20).items();

            assertThat(items.get(0).participants()).isEmpty();
        }

        @Test
        @DisplayName("TC-BKS-36 page / size / totalItems มาจากผล query (หน้า 2 ขนาด 1 จากทั้งหมด 45 ใบ)")
        void pageInfo() {
            // หมายเหตุ: PageImpl จะ "แก้" total เองถ้าหน้านี้ไม่เต็มและเป็นหน้าสุดท้าย
            // จึงต้องให้ content เต็มหน้า (size 1) ไม่งั้น total จะไม่ใช่ 45
            when(bookingRepo.findPast(eq(NUT), eq(NOW), any())).thenReturn(page(List.of(nutsRoom), 2, 1, 45));
            when(participantRepo.findByBookingIn(any())).thenReturn(List.of());
            when(identityClient.findUsers(any())).thenReturn(Map.of());

            BookingPage r = service.myBookings(NUT, "past", 2, 1);

            assertThat(r.page()).isEqualTo(2);
            assertThat(r.size()).isEqualTo(1);
            assertThat(r.totalItems()).isEqualTo(45);
            assertThat(r.items()).hasSize(1);
        }

        @Test
        @DisplayName("TC-BKS-37 identity ล่ม → IdentityUnavailableException (handler → 503)")
        void identityDown() {
            when(bookingRepo.findUpcoming(eq(NUT), eq(NOW), any())).thenReturn(page(List.of(nutsRoom), 0, 20, 1));
            when(participantRepo.findByBookingIn(any())).thenReturn(List.of());
            when(identityClient.findUsers(any())).thenThrow(new IdentityUnavailableException());

            assertThatThrownBy(() -> service.myBookings(NUT, "upcoming", 0, 20))
                    .isInstanceOf(IdentityUnavailableException.class);
        }
    }
}
