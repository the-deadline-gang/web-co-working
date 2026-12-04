package com.cosync.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.dto.availability.AvailabilityResponse;
import com.cosync.booking.dto.setting.BookingSettingsRequest;
import com.cosync.booking.entity.BookingSetting;
import com.cosync.booking.entity.Equipment;
import com.cosync.booking.entity.EquipmentType;
import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.ServiceRate;
import com.cosync.booking.entity.Zone;
import com.cosync.booking.entity.enumtype.RateUnit;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.repository.BookingRepository;
import com.cosync.booking.repository.BookingSettingRepository;
import com.cosync.booking.repository.EquipmentRepository;
import com.cosync.booking.repository.ResourceRepository;
import com.cosync.booking.repository.ServiceRateRepository;

/**
 * GET /availability: ห้อง / โต๊ะ ตัดห้องที่ซ้อน · Day Pass นับโควตา (BR-12) และซื้อของวันนี้ได้จนถึงเวลาปิด
 * "ตอนนี้" = 3 ธ.ค. 2026 10:00 เวลาไทย (Clock.fixed) · ค่าตั้งตาม seed V2 (08:00–22:00, ล่วงหน้า 30 วัน)
 */
@ExtendWith(MockitoExtension.class)
class AvailabilityServiceTest {

    /** 2026-12-03 10:00 เวลาไทย */
    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 10);

    @Mock BookingRepository bookingRepo;
    @Mock ResourceRepository resourceRepo;
    @Mock BookingSettingRepository settingRepo;
    @Mock ServiceRateRepository rateRepo;
    @Mock EquipmentRepository equipmentRepo;

    AvailabilityService service;

    Resource room1;
    Resource room2;
    ServiceRate meetingRate;

    @BeforeEach
    void setUp() throws Exception {
        service = new AvailabilityService(bookingRepo, resourceRepo, settingRepo, rateRepo, equipmentRepo,
                Clock.fixed(NOW, ZoneOffset.UTC));

        Zone zoneB = new Zone("B");
        room1 = withId(Resource.bookable(zoneB, "B-ROOM-01", ServiceType.MEETING, 4, new BigDecimal("12.00"), null), 6L);
        room2 = withId(Resource.bookable(zoneB, "B-ROOM-02", ServiceType.MEETING, 6, new BigDecimal("18.00"), null), 7L);
        meetingRate = new ServiceRate(ServiceType.MEETING, "ห้องประชุม", new BigDecimal("120.00"), RateUnit.HOUR,
                new BigDecimal("0.00"));

        lenient().when(settingRepo.findById(BookingSetting.SINGLETON_ID)).thenReturn(Optional.of(seedSetting()));
    }

    private static Resource withId(Resource r, Long id) {
        ReflectionTestUtils.setField(r, "id", id);
        return r;
    }

    private static BookingSetting seedSetting() throws Exception {
        Constructor<BookingSetting> c = BookingSetting.class.getDeclaredConstructor();
        c.setAccessible(true);
        BookingSetting s = c.newInstance();
        s.update(new BookingSettingsRequest(LocalTime.of(8, 0), LocalTime.of(22, 0), 30, 10, 15, 15, 30, 24, 2, 3, 3),
                "SYSTEM");
        return s;
    }

    private static Instant th(LocalDate d, int hour) {
        return d.atTime(hour, 0).atZone(java.time.ZoneId.of("Asia/Bangkok")).toInstant();
    }

    private AvailabilityResponse meeting(int startHour, int endHour) {
        return service.find(ServiceType.MEETING, DAY, LocalTime.of(startHour, 0), LocalTime.of(endHour, 0));
    }

    private void stubMeetingRooms() {
        when(rateRepo.findById(ServiceType.MEETING)).thenReturn(Optional.of(meetingRate));
        when(resourceRepo.findByServiceTypeAndActiveTrue(ServiceType.MEETING)).thenReturn(List.of(room1, room2));
    }

    private static void assertBadRequest(String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }

    // ---------------------------------------------------------------- ผลปกติ

    @Test
    @DisplayName("TC-AVL-01 ห้องประชุม 14–16 ว่างทั้ง 2 ห้อง → ได้ 2 ห้อง ราคา 2 ชม. × 120 = 240.00")
    void bothFree() {
        stubMeetingRooms();

        AvailabilityResponse r = meeting(14, 16);

        assertThat(r.serviceType()).isEqualTo(ServiceType.MEETING);
        assertThat(r.date()).isEqualTo(DAY);
        assertThat(r.start()).isEqualTo(LocalTime.of(14, 0));
        assertThat(r.dayPassRemaining()).isNull();
        assertThat(r.resources()).extracting(AvailabilityResponse.AvailableResource::code)
                .containsExactly("B-ROOM-01", "B-ROOM-02");
        assertThat(r.resources().get(0).price()).isEqualByComparingTo("240.00");
        assertThat(r.resources().get(0).zoneName()).isEqualTo("B");
        assertThat(r.resources().get(1).capacity()).isEqualTo(6);
    }

    @Test
    @DisplayName("TC-AVL-02 ห้อง 1 ถูกจองซ้อน → เหลือแค่ห้อง 2")
    void oneTaken() {
        stubMeetingRooms();
        when(bookingRepo.existsOverlap(eq(room1), any(), any(), any())).thenReturn(true);

        assertThat(meeting(14, 16).resources()).extracting(AvailabilityResponse.AvailableResource::code)
                .containsExactly("B-ROOM-02");
    }

    @Test
    @DisplayName("TC-AVL-03 ส่งเวลาไทยเข้า query: 14:00–16:00 ไทย = 07:00–09:00 UTC · now มาจาก Clock (ไม่ใช่ Instant.now())")
    void passesThaiInstantsAndClock() {
        stubMeetingRooms();

        meeting(14, 16);

        verify(bookingRepo).existsOverlap(room1, Instant.parse("2026-12-10T07:00:00Z"),
                Instant.parse("2026-12-10T09:00:00Z"), NOW);
    }

    @Test
    @DisplayName("TC-AVL-04 ส่วนลด 10% → 216.00 (2 ชม. × 120 × 0.9)")
    void discount() {
        ServiceRate discounted = new ServiceRate(ServiceType.MEETING, "ห้องประชุม", new BigDecimal("120.00"),
                RateUnit.HOUR, new BigDecimal("10.00"));
        when(rateRepo.findById(ServiceType.MEETING)).thenReturn(Optional.of(discounted));
        when(resourceRepo.findByServiceTypeAndActiveTrue(ServiceType.MEETING)).thenReturn(List.of(room1));

        assertThat(meeting(14, 16).resources().get(0).price()).isEqualByComparingTo("216.00");
    }

    @Test
    @DisplayName("TC-AVL-05 fixedEquipment เป็นรายชื่อประเภทอุปกรณ์ในห้องนั้น")
    void fixedEquipmentNames() {
        stubMeetingRooms();
        EquipmentType tv = new EquipmentType("จอ TV 55 นิ้ว", false);
        when(equipmentRepo.findByResource(room1)).thenReturn(List.of(new Equipment(tv, "EQ-F-001", room1)));

        AvailabilityResponse r = meeting(14, 16);

        assertThat(r.resources().get(0).fixedEquipment()).containsExactly("จอ TV 55 นิ้ว");
        assertThat(r.resources().get(1).fixedEquipment()).isEmpty();
    }

    @Test
    @DisplayName("TC-AVL-06 ประเภทนี้ยังไม่มีราคา → resources ว่าง (F1) ไม่ใช่ 404 และไม่ต้องหาห้อง")
    void noRate() {
        when(rateRepo.findById(ServiceType.MEETING)).thenReturn(Optional.empty());

        AvailabilityResponse r = meeting(14, 16);

        assertThat(r.resources()).isEmpty();
        verifyNoInteractions(resourceRepo, bookingRepo);
    }

    @Test
    @DisplayName("TC-AVL-07 ไม่มีห้องที่เปิดใช้งานเลย → resources ว่าง")
    void noRooms() {
        when(rateRepo.findById(ServiceType.MEETING)).thenReturn(Optional.of(meetingRate));
        when(resourceRepo.findByServiceTypeAndActiveTrue(ServiceType.MEETING)).thenReturn(List.of());

        assertThat(meeting(14, 16).resources()).isEmpty();
    }

    // ---------------------------------------------------------------- 400

    @Test
    @DisplayName("TC-AVL-08 ห้องประชุมไม่ส่ง start / end → 400 VALIDATION_FAILED")
    void missingTimes() {
        assertBadRequest("VALIDATION_FAILED", () -> service.find(ServiceType.MEETING, DAY, null, LocalTime.of(16, 0)));
        assertBadRequest("VALIDATION_FAILED", () -> service.find(ServiceType.MEETING, DAY, LocalTime.of(14, 0), null));
        verifyNoInteractions(resourceRepo, bookingRepo);
    }

    @Test
    @DisplayName("TC-AVL-09 นอกเวลาทำการ 21–23 / 07–09 → 400 OUTSIDE_OPENING_HOURS (ไม่ใช่ตอบ null)")
    void outsideHours() {
        assertBadRequest("OUTSIDE_OPENING_HOURS", () -> meeting(21, 23));
        assertBadRequest("OUTSIDE_OPENING_HOURS", () -> meeting(7, 9));
    }

    @Test
    @DisplayName("TC-AVL-10 end ≤ start → 400 INVALID_TIME_RANGE")
    void invalidRange() {
        assertBadRequest("INVALID_TIME_RANGE", () -> meeting(16, 14));
        assertBadRequest("INVALID_TIME_RANGE", () -> meeting(14, 14));
    }

    @Test
    @DisplayName("TC-AVL-11 วันนี้ 09:00 (ตอนนี้ 10:00) → DATE_IN_PAST · วันนี้ 11:00 ผ่าน (ตรวจด้วย Clock)")
    void pastUsesClock() {
        LocalDate today = LocalDate.of(2026, 12, 3);
        assertBadRequest("DATE_IN_PAST",
                () -> service.find(ServiceType.MEETING, today, LocalTime.of(9, 0), LocalTime.of(11, 0)));

        stubMeetingRooms();
        assertThat(service.find(ServiceType.MEETING, today, LocalTime.of(11, 0), LocalTime.of(12, 0)).resources())
                .hasSize(2);
    }

    @Test
    @DisplayName("TC-AVL-12 ล่วงหน้า 30 วัน (2 ม.ค.) ผ่าน · 31 วัน (3 ม.ค.) → BOOK_AHEAD_LIMIT")
    void bookAhead() {
        stubMeetingRooms();
        assertThat(service.find(ServiceType.MEETING, LocalDate.of(2027, 1, 2), LocalTime.of(8, 0), LocalTime.of(9, 0))
                .resources()).hasSize(2);

        assertBadRequest("BOOK_AHEAD_LIMIT",
                () -> service.find(ServiceType.MEETING, LocalDate.of(2027, 1, 3), LocalTime.of(8, 0), LocalTime.of(9, 0)));
    }

    @Test
    @DisplayName("TC-AVL-13 ห้องที่ถูกจอง 12–14 ไม่ซ้อนกับขอจอง 14–16 (ส่ง [start, end) ให้ query ถูกตัว)")
    void adjacentUsesHalfOpenRange() {
        stubMeetingRooms();

        meeting(14, 16);

        verify(bookingRepo).existsOverlap(room2, th(DAY, 14), th(DAY, 16), NOW);
    }

    // ---------------------------------------------------------------- Day Pass

    private Resource dayPassResource() {
        return withId(Resource.dayPass(new Zone("A"), "A-DAYPASS", 40, 40, new BigDecimal("120.00"), null), 1L);
    }

    private void stubDayPass(Resource dp) {
        when(rateRepo.findById(ServiceType.DAY_PASS)).thenReturn(Optional.of(new ServiceRate(ServiceType.DAY_PASS,
                "Day Pass", new BigDecimal("250.00"), RateUnit.DAY, new BigDecimal("0.00"))));
        when(resourceRepo.findByServiceTypeAndActiveTrue(ServiceType.DAY_PASS)).thenReturn(List.of(dp));
    }

    private AvailabilityResponse dayPass(LocalDate d) {
        return service.find(ServiceType.DAY_PASS, d, null, null);
    }

    @Test
    @DisplayName("TC-AVL-14 Day Pass ไม่ส่ง start/end → ใช้ 08:00–22:00 · เหลือ 40 · ราคาเหมาวัน 250.00")
    void dayPass_basic() {
        Resource dp = dayPassResource();
        stubDayPass(dp);

        AvailabilityResponse r = dayPass(DAY);

        assertThat(r.start()).isEqualTo(LocalTime.of(8, 0));
        assertThat(r.end()).isEqualTo(LocalTime.of(22, 0));
        assertThat(r.dayPassRemaining()).isEqualTo(40);
        assertThat(r.resources()).extracting(AvailabilityResponse.AvailableResource::code).containsExactly("A-DAYPASS");
        assertThat(r.resources().get(0).price()).isEqualByComparingTo("250.00");
    }

    @Test
    @DisplayName("TC-AVL-15 Day Pass นับช่วง 08:00–22:00 ของวันนั้น (เวลาไทย) ด้วย now จริง · ไม่ใช้การเช็คซ้อน")
    void dayPass_countsWholeDay() {
        Resource dp = dayPassResource();
        stubDayPass(dp);

        dayPass(DAY);

        verify(bookingRepo).countActive(dp, th(DAY, 8), th(DAY, 22), NOW);
        verify(bookingRepo, never()).existsOverlap(any(), any(), any(), any());
    }

    @Test
    @DisplayName("TC-AVL-16 ขายไป 39 จาก 40 → เหลือ 1 ยังแสดง")
    void dayPass_oneLeft() {
        Resource dp = dayPassResource();
        stubDayPass(dp);
        when(bookingRepo.countActive(eq(dp), any(), any(), any())).thenReturn(39L);

        AvailabilityResponse r = dayPass(DAY);

        assertThat(r.dayPassRemaining()).isEqualTo(1);
        assertThat(r.resources()).hasSize(1);
    }

    @Test
    @DisplayName("TC-AVL-17 ขายครบ 40 → ไม่แสดง resource · เหลือ 0")
    void dayPass_soldOut() {
        Resource dp = dayPassResource();
        stubDayPass(dp);
        when(bookingRepo.countActive(eq(dp), any(), any(), any())).thenReturn(40L);

        AvailabilityResponse r = dayPass(DAY);

        assertThat(r.dayPassRemaining()).isZero();
        assertThat(r.resources()).isEmpty();
    }

    @Test
    @DisplayName("TC-AVL-18 ส่ง start/end มากับ Day Pass → ไม่สนใจ ยังเป็น 08:00–22:00 (BR-20)")
    void dayPass_ignoresGivenTimes() {
        Resource dp = dayPassResource();
        stubDayPass(dp);

        AvailabilityResponse r = service.find(ServiceType.DAY_PASS, DAY, LocalTime.of(14, 0), LocalTime.of(16, 0));

        assertThat(r.start()).isEqualTo(LocalTime.of(8, 0));
        verify(bookingRepo).countActive(dp, th(DAY, 8), th(DAY, 22), NOW);
    }

    @Test
    @DisplayName("TC-AVL-19 Day Pass วันนี้ ตอนนี้ 10:00 (เลยเวลาเปิดแล้ว) → ซื้อได้ ไม่ใช่ DATE_IN_PAST")
    void dayPass_todayAfterOpening() {
        Resource dp = dayPassResource();
        stubDayPass(dp);

        AvailabilityResponse r = dayPass(LocalDate.of(2026, 12, 3));

        assertThat(r.resources()).hasSize(1);
        verify(bookingRepo).countActive(dp, th(LocalDate.of(2026, 12, 3), 8), th(LocalDate.of(2026, 12, 3), 22), NOW);
    }

    @Test
    @DisplayName("TC-AVL-20 Day Pass วันนี้ ตอนนี้ 22:30 (ปิดแล้ว) / ปิดพอดี 22:00 / เมื่อวาน → DATE_IN_PAST")
    void dayPass_afterClose() {
        LocalDate today = LocalDate.of(2026, 12, 3);
        AvailabilityService lateService = new AvailabilityService(bookingRepo, resourceRepo, settingRepo, rateRepo,
                equipmentRepo, Clock.fixed(Instant.parse("2026-12-03T15:30:00Z"), ZoneOffset.UTC));   // 22:30 ไทย
        assertBadRequest("DATE_IN_PAST", () -> lateService.find(ServiceType.DAY_PASS, today, null, null));

        AvailabilityService closingService = new AvailabilityService(bookingRepo, resourceRepo, settingRepo, rateRepo,
                equipmentRepo, Clock.fixed(Instant.parse("2026-12-03T15:00:00Z"), ZoneOffset.UTC));   // 22:00 ไทย
        assertBadRequest("DATE_IN_PAST", () -> closingService.find(ServiceType.DAY_PASS, today, null, null));

        assertBadRequest("DATE_IN_PAST", () -> dayPass(LocalDate.of(2026, 12, 2)));
        verifyNoInteractions(resourceRepo, bookingRepo);
    }

    @Test
    @DisplayName("TC-AVL-21 Day Pass ล่วงหน้า 30 วัน (2 ม.ค.) ได้ · 31 วัน (3 ม.ค.) → BOOK_AHEAD_LIMIT (ด่านอื่นยังทำงาน)")
    void dayPass_bookAhead() {
        Resource dp = dayPassResource();
        stubDayPass(dp);
        assertThat(dayPass(LocalDate.of(2027, 1, 2)).resources()).hasSize(1);

        assertBadRequest("BOOK_AHEAD_LIMIT", () -> dayPass(LocalDate.of(2027, 1, 3)));
    }

    @Test
    @DisplayName("TC-AVL-22 Day Pass ยังไม่ตั้งราคา → resources ว่าง · dayPassRemaining null")
    void dayPass_noRate() {
        when(rateRepo.findById(ServiceType.DAY_PASS)).thenReturn(Optional.empty());

        AvailabilityResponse r = dayPass(DAY);

        assertThat(r.resources()).isEmpty();
        assertThat(r.start()).isEqualTo(LocalTime.of(8, 0));
    }
}
