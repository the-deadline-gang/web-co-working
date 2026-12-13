package com.cosync.booking.controller;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.IdentityUnavailableException;
import com.cosync.booking.common.WalletUnavailableException;
import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.enumtype.BookingStatus;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.service.BookingService;

/**
 * POST /bookings/{id}/pay · POST /bookings/{id}/extend-hold
 * สมาชิกเท่านั้น · userId จาก X-User-Id · 200 · error ส่งต่อถูก code (422 พร้อม details, 503 WALLET_UNAVAILABLE)
 */
@WebMvcTest(BookingController.class)
class BookingPayControllerTest {

    private static final BookingResponse CONFIRMED = new BookingResponse(192L, "BK-000192",
            BookingStatus.CONFIRMED, BookingResponse.Role.OWNER,
            new UserSummary(12L, "U-000012", "ณัฐ", "ใจดี"),
            new BookingResponse.ResourceInfo(6L, "B-ROOM-01", ServiceType.MEETING, 4),
            Instant.parse("2026-12-10T07:00:00Z"), Instant.parse("2026-12-10T09:00:00Z"),
            new BigDecimal("240.00"), null, false, List.of(), null, null,
            Instant.parse("2026-12-03T03:00:00Z"));

    @Autowired MockMvc mockMvc;

    @MockitoBean BookingService bookingService;

    private static MockHttpServletRequestBuilder asMember(MockHttpServletRequestBuilder r, long userId) {
        return r.header("X-User-Type", "MEMBER").header("X-User-Id", String.valueOf(userId));
    }

    private static MockHttpServletRequestBuilder pay() {
        return asMember(post("/bookings/192/pay"), 12);
    }

    private static MockHttpServletRequestBuilder extend() {
        return asMember(post("/bookings/192/extend-hold"), 12);
    }

    // ---------------------------------------------------------------- pay

    @Test
    @DisplayName("TC-BKC-Y01 POST pay → 200 · pay แล้วค่อย get (คนละ transaction) · userId จาก header · bookingId จาก path")
    void pay_ok() throws Exception {
        when(bookingService.get(12L, 192L)).thenReturn(CONFIRMED);

        mockMvc.perform(pay())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingId").value(192))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        InOrder order = inOrder(bookingService);
        order.verify(bookingService).pay(12L, 192L);
        order.verify(bookingService).get(12L, 192L);
    }

    @Test
    @DisplayName("TC-BKC-Y02 POST pay เงินไม่พอ → 422 INSUFFICIENT_BALANCE พร้อม details.shortfall · ไม่เรียก get")
    void pay_insufficientBalance() throws Exception {
        doThrow(new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_BALANCE", "ยอดเงินไม่เพียงพอ",
                Map.of("balance", "50.00", "shortfall", "190.00")))
                .when(bookingService).pay(12L, 192L);

        mockMvc.perform(pay())
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"))
                .andExpect(jsonPath("$.details.shortfall").value("190.00"))
                .andExpect(jsonPath("$.details.balance").value("50.00"));
        org.mockito.Mockito.verify(bookingService, org.mockito.Mockito.never()).get(12L, 192L);
    }

    @Test
    @DisplayName("TC-BKC-Y03 POST pay wallet ล่ม → 503 WALLET_UNAVAILABLE (ไม่ใช่ 500)")
    void pay_walletDown() throws Exception {
        doThrow(new WalletUnavailableException()).when(bookingService).pay(12L, 192L);

        mockMvc.perform(pay())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("WALLET_UNAVAILABLE"));
    }

    @Test
    @DisplayName("TC-BKC-Y04 POST pay แล้ว identity ล่มตอน get → 503 IDENTITY_UNAVAILABLE (จ่ายสำเร็จแล้ว กดซ้ำไม่ตัดซ้ำ)")
    void pay_identityDownAfterPaid() throws Exception {
        when(bookingService.get(12L, 192L)).thenThrow(new IdentityUnavailableException());

        mockMvc.perform(pay())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IDENTITY_UNAVAILABLE"));
    }

    @Test
    @DisplayName("TC-BKC-Y05 POST pay หมดเวลา → 409 HOLD_EXPIRED · สถานะไม่ถูกต้อง → 409 INVALID_STATE")
    void pay_conflicts() throws Exception {
        doThrow(new ApiException(HttpStatus.CONFLICT, "HOLD_EXPIRED", "หมดเวลา"))
                .doThrow(new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "สถานะไม่ถูกต้อง"))
                .when(bookingService).pay(12L, 192L);

        mockMvc.perform(pay())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_EXPIRED"));
        mockMvc.perform(pay())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    @DisplayName("TC-BKC-Y06 POST pay ผู้ร่วมกด → 403 NOT_BOOKING_OWNER · คนนอก → 404 BOOKING_NOT_FOUND")
    void pay_notOwner() throws Exception {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "เฉพาะเจ้าของ"))
                .when(bookingService).pay(45L, 192L);
        doThrow(new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "ไม่พบการจองนี้"))
                .when(bookingService).pay(99L, 192L);

        mockMvc.perform(asMember(post("/bookings/192/pay"), 45))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_BOOKING_OWNER"));
        mockMvc.perform(asMember(post("/bookings/192/pay"), 99))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }

    @Test
    @DisplayName("TC-BKC-Y07 POST pay พนักงาน / ไม่ login → 403 · ไม่มี X-User-Id → 400 · id ไม่ใช่ตัวเลข → 400 · ไม่ถึง service")
    void pay_auth() throws Exception {
        mockMvc.perform(post("/bookings/192/pay").header("X-User-Type", "STAFF").header("X-User-Id", "4"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/pay"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/pay").header("X-User-Type", "MEMBER"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asMember(post("/bookings/abc/pay"), 12))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }

    // ---------------------------------------------------------------- extend-hold

    @Test
    @DisplayName("TC-BKC-Y10 POST extend-hold → 200 · extendHold แล้วค่อย get · userId จาก header")
    void extend_ok() throws Exception {
        when(bookingService.get(12L, 192L)).thenReturn(CONFIRMED);

        mockMvc.perform(extend())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingId").value(192));

        InOrder order = inOrder(bookingService);
        order.verify(bookingService).extendHold(12L, 192L);
        order.verify(bookingService).get(12L, 192L);
    }

    @Test
    @DisplayName("TC-BKC-Y11 POST extend-hold ต่อไปแล้ว → 409 HOLD_ALREADY_EXTENDED · หมดเวลา → 409 HOLD_EXPIRED")
    void extend_conflicts() throws Exception {
        doThrow(new ApiException(HttpStatus.CONFLICT, "HOLD_ALREADY_EXTENDED", "ต่อไปแล้ว"))
                .doThrow(new ApiException(HttpStatus.CONFLICT, "HOLD_EXPIRED", "หมดเวลา"))
                .when(bookingService).extendHold(12L, 192L);

        mockMvc.perform(extend())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_ALREADY_EXTENDED"));
        mockMvc.perform(extend())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_EXPIRED"));
    }

    @Test
    @DisplayName("TC-BKC-Y12 POST extend-hold ผู้ร่วมกด → 403 NOT_BOOKING_OWNER")
    void extend_notOwner() throws Exception {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "เฉพาะเจ้าของ"))
                .when(bookingService).extendHold(45L, 192L);

        mockMvc.perform(asMember(post("/bookings/192/extend-hold"), 45))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_BOOKING_OWNER"));
    }

    @Test
    @DisplayName("TC-BKC-Y13 POST extend-hold พนักงาน / ไม่ login → 403 · ไม่มี X-User-Id → 400 · ไม่ถึง service")
    void extend_auth() throws Exception {
        mockMvc.perform(post("/bookings/192/extend-hold").header("X-User-Type", "STAFF").header("X-User-Id", "4"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/extend-hold"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/extend-hold").header("X-User-Type", "MEMBER"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }
}
