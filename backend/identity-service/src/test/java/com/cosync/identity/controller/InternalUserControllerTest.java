package com.cosync.identity.controller;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.cosync.identity.common.ApiException;
import com.cosync.identity.dto.internal.UserSummary;
import com.cosync.identity.service.InternalUserService;

/** /internal/users: ต้องมี X-Internal-Token ถูกต้อง (booking เรียก) · header ของสมาชิก/พนักงานไม่ช่วย */
@WebMvcTest(InternalUserController.class)
@TestPropertySource(properties = "app.internal.token=" + InternalUserControllerTest.TOKEN)
class InternalUserControllerTest {

    static final String TOKEN = "test-internal-token";

    private static final UserSummary NUT = new UserSummary(12L, "U-000012", "ณัฐ", "ใจดี");
    private static final UserSummary MINT = new UserSummary(45L, "U-000045", "มินท์", "สุขใจ");

    @Autowired MockMvc mockMvc;

    @MockitoBean InternalUserService internalUserService;

    @Test
    @DisplayName("TC-IUS-H01 ไม่มี token / token ผิด → 401 INVALID_INTERNAL_TOKEN ไม่ถึง service")
    void rejectsWithoutToken() throws Exception {
        mockMvc.perform(get("/internal/users").param("ids", "12"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_TOKEN"));
        mockMvc.perform(get("/internal/users/by-email").param("email", "a@b.com")
                        .header("X-Internal-Token", "wrong"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(internalUserService);
    }

    @Test
    @DisplayName("TC-IUS-H02 สมาชิก / พนักงานที่มีทุกสิทธิ์ แต่ไม่มี token → 401 (header จาก Gateway ใช้แทนไม่ได้)")
    void userHeadersDoNotHelp() throws Exception {
        mockMvc.perform(get("/internal/users").param("ids", "12").header("X-User-Type", "MEMBER"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/internal/users").param("ids", "12")
                        .header("X-User-Type", "STAFF").header("X-Permissions", "role.manage,setting.manage"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(internalUserService);
    }

    @Test
    @DisplayName("TC-IUS-H03 GET /internal/users?ids=12,45 → แปลงเป็น List<Long> · key ตาม spec UserSummary")
    void byIds() throws Exception {
        when(internalUserService.byIds(List.of(12L, 45L))).thenReturn(List.of(NUT, MINT));

        mockMvc.perform(get("/internal/users").param("ids", "12,45").header("X-Internal-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].userId").value(12))
                .andExpect(jsonPath("$[0].displayId").value("U-000012"))
                .andExpect(jsonPath("$[0].firstName").value("ณัฐ"))
                .andExpect(jsonPath("$[1].lastName").value("สุขใจ"));
        verify(internalUserService).byIds(List.of(12L, 45L));
    }

    @Test
    @DisplayName("TC-IUS-H04 ids ไม่ใช่ตัวเลข / ไม่ส่ง ids → 400 ไม่ถึง service")
    void byIds_badParam() throws Exception {
        mockMvc.perform(get("/internal/users").param("ids", "12,abc").header("X-Internal-Token", TOKEN))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/internal/users").header("X-Internal-Token", TOKEN))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(internalUserService);
    }

    @Test
    @DisplayName("TC-IUS-H05 ids เกิน 100 → 400 VALIDATION_FAILED (ส่งต่อจาก service)")
    void byIds_tooMany() throws Exception {
        when(internalUserService.byIds(anyList())).thenThrow(
                new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "ขอได้ครั้งละไม่เกิน 100 คน"));

        mockMvc.perform(get("/internal/users").param("ids", "1,2,3").header("X-Internal-Token", TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("TC-IUS-H06 GET /internal/users/by-email → 200 · ไม่พบ → 404 USER_NOT_FOUND")
    void byEmail() throws Exception {
        when(internalUserService.byEmail("mint@mail.com")).thenReturn(MINT);
        mockMvc.perform(get("/internal/users/by-email").param("email", "mint@mail.com")
                        .header("X-Internal-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(45));

        when(internalUserService.byEmail("nobody@mail.com")).thenThrow(
                new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "ไม่พบผู้ใช้"));
        mockMvc.perform(get("/internal/users/by-email").param("email", "nobody@mail.com")
                        .header("X-Internal-Token", TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }
}
