package com.cosync.booking.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.IdentityUnavailableException;
import com.cosync.booking.dto.booking.BookingPage;
import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.booking.CreateBookingRequest;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.enumtype.BookingStatus;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.service.BookingService;

/** POST /bookings และ GET /bookings/{id}: สมาชิกเท่านั้น · userId จาก X-User-Id · 201 · error ส่งต่อถูก code */
@WebMvcTest(BookingController.class)
class BookingControllerTest {

    private static final String BODY = """
            {"resourceId": 6, "startAt": "2026-12-10T14:00:00+07:00", "endAt": "2026-12-10T16:00:00+07:00"}
            """;

    private static final BookingResponse BOOKING = new BookingResponse(192L, "BK-000192",
            BookingStatus.PENDING_PAYMENT, BookingResponse.Role.OWNER,
            new UserSummary(12L, "U-000012", "ณัฐ", "ใจดี"),
            new BookingResponse.ResourceInfo(6L, "B-ROOM-01", ServiceType.MEETING, 4),
            Instant.parse("2026-12-10T07:00:00Z"), Instant.parse("2026-12-10T09:00:00Z"),
            new BigDecimal("240.00"), Instant.parse("2026-12-03T03:10:00Z"), false, List.of(), null, null,
            Instant.parse("2026-12-03T03:00:00Z"));

    @Autowired MockMvc mockMvc;

    @MockitoBean BookingService bookingService;

    private static MockHttpServletRequestBuilder asMember(MockHttpServletRequestBuilder r, long userId) {
        return r.header("X-User-Type", "MEMBER").header("X-User-Id", String.valueOf(userId));
    }

    private static MockHttpServletRequestBuilder postBooking(String body) {
        return asMember(post("/bookings"), 12).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    @DisplayName("TC-BKC-H01 POST → 201 · create แล้วค่อย get (คนละ transaction) · key ตาม spec")
    void create_ok() throws Exception {
        when(bookingService.create(eq(12L), any())).thenReturn(192L);
        when(bookingService.get(12L, 192L)).thenReturn(BOOKING);

        mockMvc.perform(postBooking(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookingId").value(192))
                .andExpect(jsonPath("$.displayId").value("BK-000192"))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.myRole").value("OWNER"))
                .andExpect(jsonPath("$.owner.firstName").value("ณัฐ"))
                .andExpect(jsonPath("$.resource.code").value("B-ROOM-01"))
                .andExpect(jsonPath("$.price").value(240.00))
                .andExpect(jsonPath("$.holdUntil").exists())
                .andExpect(jsonPath("$.participants").isArray());

        InOrder order = inOrder(bookingService);
        order.verify(bookingService).create(eq(12L), any());
        order.verify(bookingService).get(12L, 192L);
    }

    @Test
    @DisplayName("TC-BKC-H02 POST ส่งเวลา +07:00 ถึง service เป็นจุดเวลาเดียวกัน")
    void create_passesOffsetDateTime() throws Exception {
        when(bookingService.create(eq(12L), any())).thenReturn(192L);
        when(bookingService.get(12L, 192L)).thenReturn(BOOKING);

        mockMvc.perform(postBooking(BODY)).andExpect(status().isCreated());

        ArgumentCaptor<CreateBookingRequest> captor = ArgumentCaptor.forClass(CreateBookingRequest.class);
        org.mockito.Mockito.verify(bookingService).create(eq(12L), captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().startAt().toInstant())
                .isEqualTo(OffsetDateTime.parse("2026-12-10T07:00:00Z").toInstant());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().resourceId()).isEqualTo(6L);
    }

    @Test
    @DisplayName("TC-BKC-H03 POST ไม่ส่ง resourceId / startAt → 400 พร้อม details ไม่ถึง service")
    void create_missingFields() throws Exception {
        mockMvc.perform(postBooking("{\"endAt\": \"2026-12-10T16:00:00+07:00\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.resourceId").exists())
                .andExpect(jsonPath("$.details.startAt").exists());
        verifyNoInteractions(bookingService);
    }

    @Test
    @DisplayName("TC-BKC-H04 POST เวลารูปแบบผิด → 400 ไม่ถึง service")
    void create_badTime() throws Exception {
        mockMvc.perform(postBooking("{\"resourceId\": 6, \"startAt\": \"10/12/2026 14:00\", \"endAt\": \"x\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }

    @Test
    @DisplayName("TC-BKC-H05 POST พนักงาน / ไม่ login → 403 · ไม่มี X-User-Id → 400")
    void create_auth() throws Exception {
        mockMvc.perform(post("/bookings").header("X-User-Type", "STAFF").header("X-User-Id", "4")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings").header("X-User-Type", "MEMBER")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }

    @Test
    @DisplayName("TC-BKC-H06 POST ซ้อน → 409 SLOT_TAKEN · Day Pass เต็ม → 409 DAY_PASS_SOLD_OUT")
    void create_conflicts() throws Exception {
        when(bookingService.create(eq(12L), any()))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "SLOT_TAKEN", "ช่วงเวลานี้ไม่ว่างแล้ว"))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "DAY_PASS_SOLD_OUT", "เต็มแล้ว"));

        mockMvc.perform(postBooking(BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SLOT_TAKEN"));
        mockMvc.perform(postBooking(BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DAY_PASS_SOLD_OUT"));
    }

    @Test
    @DisplayName("TC-BKC-H07 GET /bookings/192 → 200 ส่ง userId จาก header ไปตรวจสิทธิ์")
    void get_ok() throws Exception {
        when(bookingService.get(12L, 192L)).thenReturn(BOOKING);

        mockMvc.perform(asMember(get("/bookings/192"), 12))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingId").value(192));
    }

    @Test
    @DisplayName("TC-BKC-H08 GET ไม่ใช่ของตัวเอง → 404 BOOKING_NOT_FOUND · id ไม่ใช่ตัวเลข → 400")
    void get_notFound() throws Exception {
        when(bookingService.get(99L, 192L))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "ไม่พบการจองนี้"));

        mockMvc.perform(asMember(get("/bookings/192"), 99))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
        mockMvc.perform(asMember(get("/bookings/abc"), 12))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC-BKC-H09 identity ล่ม → 503 IDENTITY_UNAVAILABLE (ไม่ใช่ 500)")
    void identityDown() throws Exception {
        when(bookingService.get(12L, 192L)).thenThrow(new IdentityUnavailableException());

        mockMvc.perform(asMember(get("/bookings/192"), 12))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IDENTITY_UNAVAILABLE"));
    }

    // ---------------------------------------------------------------- /me/bookings

    @Test
    @DisplayName("TC-BKC-H10 GET /me/bookings ไม่ส่ง param → upcoming หน้า 0 ขนาด 20 · key ตาม spec BookingPage")
    void myBookings_defaults() throws Exception {
        when(bookingService.myBookings(12L, "upcoming", 0, 20)).thenReturn(new BookingPage(List.of(BOOKING), 0, 20, 1));

        mockMvc.perform(asMember(get("/me/bookings"), 12))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].bookingId").value(192))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalItems").value(1));
        org.mockito.Mockito.verify(bookingService).myBookings(12L, "upcoming", 0, 20);
    }

    @Test
    @DisplayName("TC-BKC-H11 ?scope=past&page=2&size=10 → ส่งต่อให้ service ตามนั้น")
    void myBookings_params() throws Exception {
        when(bookingService.myBookings(12L, "past", 2, 10)).thenReturn(new BookingPage(List.of(), 2, 10, 0));

        mockMvc.perform(asMember(get("/me/bookings"), 12).param("scope", "past").param("page", "2").param("size", "10"))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(bookingService).myBookings(12L, "past", 2, 10);
    }

    @Test
    @DisplayName("TC-BKC-H12 size = 101 / size = 0 / page = -1 → 400 ไม่ถึง service (spec: size 1–100, page ≥ 0)")
    void myBookings_badPaging() throws Exception {
        mockMvc.perform(asMember(get("/me/bookings"), 12).param("size", "101")).andExpect(status().isBadRequest());
        mockMvc.perform(asMember(get("/me/bookings"), 12).param("size", "0")).andExpect(status().isBadRequest());
        mockMvc.perform(asMember(get("/me/bookings"), 12).param("page", "-1")).andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }

    @Test
    @DisplayName("TC-BKC-H13 พนักงาน / ไม่ login → 403")
    void myBookings_memberOnly() throws Exception {
        mockMvc.perform(get("/me/bookings").header("X-User-Type", "STAFF").header("X-User-Id", "4"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/me/bookings")).andExpect(status().isForbidden());
        verifyNoInteractions(bookingService);
    }
}
