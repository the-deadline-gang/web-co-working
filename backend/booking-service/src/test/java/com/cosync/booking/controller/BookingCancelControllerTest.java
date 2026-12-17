package com.cosync.booking.controller;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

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
import com.cosync.booking.dto.booking.CancelPreviewResponse;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.enumtype.BookingStatus;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.service.BookingService;

/**
 * GET /bookings/{id}/cancel-preview · POST /bookings/{id}/cancel
 * สมาชิกเท่านั้น · userId จาก X-User-Id · ไม่มี request body · 200 · error ส่งต่อถูก code
 */
@WebMvcTest(BookingController.class)
class BookingCancelControllerTest {

    private static final BookingResponse CANCELLED = new BookingResponse(192L, "BK-000192",
            BookingStatus.CANCELLED, BookingResponse.Role.OWNER,
            new UserSummary(12L, "U-000012", "ณัฐ", "ใจดี"),
            new BookingResponse.ResourceInfo(6L, "B-ROOM-01", ServiceType.MEETING, 4),
            Instant.parse("2026-12-10T07:00:00Z"), Instant.parse("2026-12-10T09:00:00Z"),
            new BigDecimal("240.00"), null, false, List.of(),
            Instant.parse("2026-12-05T02:00:00Z"), new BigDecimal("120.00"),
            Instant.parse("2026-12-03T03:00:00Z"));

    @Autowired MockMvc mockMvc;

    @MockitoBean BookingService bookingService;

    private static MockHttpServletRequestBuilder asMember(MockHttpServletRequestBuilder r, long userId) {
        return r.header("X-User-Type", "MEMBER").header("X-User-Id", String.valueOf(userId));
    }

    private static MockHttpServletRequestBuilder preview() {
        return asMember(get("/bookings/192/cancel-preview"), 12);
    }

    private static MockHttpServletRequestBuilder cancel() {
        return asMember(post("/bookings/192/cancel"), 12);
    }

    // ---------------------------------------------------------------- cancel-preview

    @Test
    @DisplayName("TC-BKC-X01 GET cancel-preview → 200 · key ตาม spec CancelPreview · userId จาก header · bookingId จาก path")
    void preview_ok() throws Exception {
        when(bookingService.previewCancel(12L, 192L))
                .thenReturn(new CancelPreviewResponse(new BigDecimal("5.50"), 50, new BigDecimal("120.00")));

        mockMvc.perform(preview())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hoursBeforeStart").value(5.50))
                .andExpect(jsonPath("$.refundPct").value(50))
                .andExpect(jsonPath("$.refundAmount").value(120.00));
    }

    @Test
    @DisplayName("TC-BKC-X02 GET cancel-preview ยกเลิกไม่ได้ → 409 NOT_CANCELLABLE")
    void preview_notCancellable() throws Exception {
        when(bookingService.previewCancel(12L, 192L))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "NOT_CANCELLABLE", "การจองเริ่มแล้ว"));

        mockMvc.perform(preview())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_CANCELLABLE"));
    }

    @Test
    @DisplayName("TC-BKC-X03 GET cancel-preview ผู้ร่วม → 403 NOT_BOOKING_OWNER · คนนอก → 404 BOOKING_NOT_FOUND")
    void preview_notOwner() throws Exception {
        when(bookingService.previewCancel(45L, 192L))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "เฉพาะเจ้าของ"));
        when(bookingService.previewCancel(99L, 192L))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "ไม่พบการจองนี้"));

        mockMvc.perform(asMember(get("/bookings/192/cancel-preview"), 45))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_BOOKING_OWNER"));
        mockMvc.perform(asMember(get("/bookings/192/cancel-preview"), 99))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }

    @Test
    @DisplayName("TC-BKC-X04 GET cancel-preview พนักงาน / ไม่ login → 403 · ไม่มี X-User-Id → 400 · id ไม่ใช่ตัวเลข → 400 · ไม่ถึง service")
    void preview_auth() throws Exception {
        mockMvc.perform(get("/bookings/192/cancel-preview").header("X-User-Type", "STAFF").header("X-User-Id", "4"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/bookings/192/cancel-preview"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/bookings/192/cancel-preview").header("X-User-Type", "MEMBER"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asMember(get("/bookings/abc/cancel-preview"), 12))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }

    // ---------------------------------------------------------------- cancel

    @Test
    @DisplayName("TC-BKC-X10 POST cancel → 200 · cancel แล้วค่อย get (คนละ transaction) · มี status CANCELLED + refundAmount")
    void cancel_ok() throws Exception {
        when(bookingService.get(12L, 192L)).thenReturn(CANCELLED);

        mockMvc.perform(cancel())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingId").value(192))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.refundAmount").value(120.00));

        InOrder order = inOrder(bookingService);
        order.verify(bookingService).cancel(12L, 192L);
        order.verify(bookingService).get(12L, 192L);
    }

    @Test
    @DisplayName("TC-BKC-X11 POST cancel ยกเลิกไม่ได้ → 409 NOT_CANCELLABLE · ไม่เรียก get")
    void cancel_notCancellable() throws Exception {
        doThrow(new ApiException(HttpStatus.CONFLICT, "NOT_CANCELLABLE", "สถานะการจองไม่ถูกต้อง"))
                .when(bookingService).cancel(12L, 192L);

        mockMvc.perform(cancel())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_CANCELLABLE"));
        verify(bookingService, never()).get(12L, 192L);
    }

    @Test
    @DisplayName("TC-BKC-X12 POST cancel wallet ล่ม → 503 WALLET_UNAVAILABLE (ไม่ใช่ 500)")
    void cancel_walletDown() throws Exception {
        doThrow(new WalletUnavailableException()).when(bookingService).cancel(12L, 192L);

        mockMvc.perform(cancel())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("WALLET_UNAVAILABLE"));
    }

    @Test
    @DisplayName("TC-BKC-X13 POST cancel สำเร็จแล้ว identity ล่มตอน get → 503 IDENTITY_UNAVAILABLE (ยกเลิกและคืนเงินไปแล้ว กดซ้ำได้ 409 ไม่คืนซ้ำ)")
    void cancel_identityDownAfterCancelled() throws Exception {
        when(bookingService.get(12L, 192L)).thenThrow(new IdentityUnavailableException());

        mockMvc.perform(cancel())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IDENTITY_UNAVAILABLE"));
    }

    @Test
    @DisplayName("TC-BKC-X14 POST cancel ผู้ร่วม → 403 NOT_BOOKING_OWNER · คนนอก → 404")
    void cancel_notOwner() throws Exception {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "เฉพาะเจ้าของ"))
                .when(bookingService).cancel(45L, 192L);
        doThrow(new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "ไม่พบการจองนี้"))
                .when(bookingService).cancel(99L, 192L);

        mockMvc.perform(asMember(post("/bookings/192/cancel"), 45))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_BOOKING_OWNER"));
        mockMvc.perform(asMember(post("/bookings/192/cancel"), 99))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }

    @Test
    @DisplayName("TC-BKC-X15 POST cancel พนักงาน / ไม่ login → 403 · ไม่มี X-User-Id → 400 · ไม่ถึง service")
    void cancel_auth() throws Exception {
        mockMvc.perform(post("/bookings/192/cancel").header("X-User-Type", "STAFF").header("X-User-Id", "4"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/cancel"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/cancel").header("X-User-Type", "MEMBER"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }
}
