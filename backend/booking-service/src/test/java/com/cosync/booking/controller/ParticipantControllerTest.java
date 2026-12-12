package com.cosync.booking.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.IdentityUnavailableException;
import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.service.BookingService;

/**
 * POST /bookings/{id}/participants · DELETE /bookings/{id}/participants/{userId} · POST /bookings/{id}/leave
 * สมาชิกเท่านั้น · userId คนเรียกมาจาก X-User-Id · 201 / 204 · error ส่งต่อถูก code
 */
@WebMvcTest(ParticipantController.class)
class ParticipantControllerTest {

    private static final String INVITE_BODY = "{\"email\": \"mint@example.com\"}";

    private static final BookingResponse.ParticipantInfo MINT = new BookingResponse.ParticipantInfo(
            new UserSummary(45L, "U-000045", "มินท์", "สุขใจ"), Instant.parse("2026-12-03T03:00:00Z"), false);

    @Autowired MockMvc mockMvc;

    @MockitoBean BookingService bookingService;

    private static MockHttpServletRequestBuilder asMember(MockHttpServletRequestBuilder r, long userId) {
        return r.header("X-User-Type", "MEMBER").header("X-User-Id", String.valueOf(userId));
    }

    private static MockHttpServletRequestBuilder invite(String body) {
        return asMember(post("/bookings/192/participants"), 12)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    // ---------------------------------------------------------------- invite

    @Test
    @DisplayName("TC-BKC-P01 POST เชิญ → 201 · userId จาก header · bookingId จาก path · email จาก body · key ตาม spec")
    void invite_ok() throws Exception {
        when(bookingService.invite(12L, 192L, "mint@example.com")).thenReturn(MINT);

        mockMvc.perform(invite(INVITE_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.userId").value(45))
                .andExpect(jsonPath("$.user.displayId").value("U-000045"))
                .andExpect(jsonPath("$.user.firstName").value("มินท์"))
                .andExpect(jsonPath("$.invitedAt").exists())
                .andExpect(jsonPath("$.checkedIn").value(false));
        verify(bookingService).invite(12L, 192L, "mint@example.com");
    }

    @Test
    @DisplayName("TC-BKC-P02 POST เชิญ ไม่ส่ง email / ส่งค่าว่าง / ไม่ใช่รูปแบบอีเมล → 400 ไม่ถึง service")
    void invite_badEmail() throws Exception {
        mockMvc.perform(invite("{}")).andExpect(status().isBadRequest());
        mockMvc.perform(invite("{\"email\": \"\"}")).andExpect(status().isBadRequest());
        mockMvc.perform(invite("{\"email\": \"not-an-email\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }

    @Test
    @DisplayName("TC-BKC-P03 POST เชิญ service ตอบ 409 CAPACITY_FULL / 404 USER_NOT_FOUND / 403 → ส่งต่อ code เดิม")
    void invite_errorsPassedThrough() throws Exception {
        when(bookingService.invite(12L, 192L, "mint@example.com"))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "CAPACITY_FULL", "ห้องนี้เต็มแล้ว"))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "ไม่พบผู้ใช้"))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "เฉพาะเจ้าของ"));

        mockMvc.perform(invite(INVITE_BODY)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CAPACITY_FULL"));
        mockMvc.perform(invite(INVITE_BODY)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        mockMvc.perform(invite(INVITE_BODY)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_BOOKING_OWNER"));
    }

    @Test
    @DisplayName("TC-BKC-P04 POST เชิญ identity ล่ม → 503 IDENTITY_UNAVAILABLE")
    void invite_identityDown() throws Exception {
        when(bookingService.invite(12L, 192L, "mint@example.com")).thenThrow(new IdentityUnavailableException());

        mockMvc.perform(invite(INVITE_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IDENTITY_UNAVAILABLE"));
    }

    @Test
    @DisplayName("TC-BKC-P05 POST เชิญ พนักงาน / ไม่ login → 403 · ไม่ถึง service")
    void invite_memberOnly() throws Exception {
        mockMvc.perform(post("/bookings/192/participants").header("X-User-Type", "STAFF").header("X-User-Id", "4")
                .contentType(MediaType.APPLICATION_JSON).content(INVITE_BODY)).andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/participants")
                .contentType(MediaType.APPLICATION_JSON).content(INVITE_BODY)).andExpect(status().isForbidden());
        verifyNoInteractions(bookingService);
    }

    // ---------------------------------------------------------------- remove

    @Test
    @DisplayName("TC-BKC-P06 DELETE ลบ → 204 ไม่มี body · ผู้เรียก (header 12) ต่างจากผู้ถูกลบ (path 45) ไม่สลับกัน")
    void remove_ok() throws Exception {
        mockMvc.perform(asMember(delete("/bookings/192/participants/45"), 12))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(bookingService).removeParticipant(12L, 192L, 45L);
    }

    @Test
    @DisplayName("TC-BKC-P07 DELETE ลบ service ตอบ 409 BOOKING_STARTED / 404 PARTICIPANT_NOT_FOUND → ส่งต่อ code เดิม")
    void remove_errorsPassedThrough() throws Exception {
        doThrow(new ApiException(HttpStatus.CONFLICT, "BOOKING_STARTED", "การจองเริ่มแล้ว"))
                .doThrow(new ApiException(HttpStatus.NOT_FOUND, "PARTICIPANT_NOT_FOUND", "ไม่พบผู้ร่วมใช้"))
                .when(bookingService).removeParticipant(12L, 192L, 45L);

        mockMvc.perform(asMember(delete("/bookings/192/participants/45"), 12))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BOOKING_STARTED"));
        mockMvc.perform(asMember(delete("/bookings/192/participants/45"), 12))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PARTICIPANT_NOT_FOUND"));
    }

    @Test
    @DisplayName("TC-BKC-P08 DELETE ลบ พนักงาน / ไม่ login → 403 · userId ใน path ไม่ใช่ตัวเลข → 400")
    void remove_guards() throws Exception {
        mockMvc.perform(delete("/bookings/192/participants/45").header("X-User-Type", "STAFF").header("X-User-Id", "4"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/bookings/192/participants/45")).andExpect(status().isForbidden());
        mockMvc.perform(asMember(delete("/bookings/192/participants/abc"), 12)).andExpect(status().isBadRequest());
        verifyNoInteractions(bookingService);
    }

    // ---------------------------------------------------------------- leave

    @Test
    @DisplayName("TC-BKC-P09 POST leave → 204 ไม่มี body · userId จาก header (ผู้ร่วมที่กดออก)")
    void leave_ok() throws Exception {
        mockMvc.perform(asMember(post("/bookings/192/leave"), 45))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(bookingService).leave(45L, 192L);
    }

    @Test
    @DisplayName("TC-BKC-P10 POST leave service ตอบ 404 → ส่งต่อ BOOKING_NOT_FOUND")
    void leave_notFound() throws Exception {
        doThrow(new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "ไม่พบการจองนี้"))
                .when(bookingService).leave(any(), any());

        mockMvc.perform(asMember(post("/bookings/192/leave"), 12))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }

    @Test
    @DisplayName("TC-BKC-P11 POST leave พนักงาน / ไม่ login → 403 · ไม่ถึง service")
    void leave_memberOnly() throws Exception {
        mockMvc.perform(post("/bookings/192/leave").header("X-User-Type", "STAFF").header("X-User-Id", "4"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/bookings/192/leave")).andExpect(status().isForbidden());
        verifyNoInteractions(bookingService);
    }
}
