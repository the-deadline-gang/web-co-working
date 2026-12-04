package com.cosync.booking.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.dto.availability.AvailabilityResponse;
import com.cosync.booking.dto.availability.AvailabilityResponse.AvailableResource;
import com.cosync.booking.dto.rate.RateResponse;
import com.cosync.booking.entity.enumtype.RateUnit;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.service.AvailabilityService;
import com.cosync.booking.service.RateService;

/** /services (สาธารณะ) · /availability จะเพิ่มทีหลัง */
@WebMvcTest(CatalogController.class)
class CatalogControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean RateService rateService;
    @MockitoBean AvailabilityService availabilityService;

    @Test
    @DisplayName("TC-CAT-H01 GET /services ไม่มี header เลย (ยังไม่ login) → 200 พร้อมราคา key ตาม spec")
    void services_public() throws Exception {
        when(rateService.list()).thenReturn(List.of(
                new RateResponse(ServiceType.DAY_PASS, "Day Pass", new BigDecimal("250.00"), RateUnit.DAY, new BigDecimal("0.00")),
                new RateResponse(ServiceType.MEETING, "ห้องประชุม", new BigDecimal("120.00"), RateUnit.HOUR, new BigDecimal("10.00"))));

        mockMvc.perform(get("/services"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].serviceType").value("DAY_PASS"))
                .andExpect(jsonPath("$[0].unit").value("DAY"))
                .andExpect(jsonPath("$[1].name").value("ห้องประชุม"))
                .andExpect(jsonPath("$[1].rate").value(120.00))
                .andExpect(jsonPath("$[1].discountPct").value(10.00));
    }

    @Test
    @DisplayName("TC-CAT-H02 สมาชิก / พนักงานเรียกก็ได้ 200 เหมือนกัน")
    void services_anyone() throws Exception {
        when(rateService.list()).thenReturn(List.of());

        mockMvc.perform(get("/services").header("X-User-Type", "MEMBER")).andExpect(status().isOk());
        mockMvc.perform(get("/services").header("X-User-Type", "STAFF")).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- /availability

    private static final AvailabilityResponse MEETING_14_16 = new AvailabilityResponse(
            ServiceType.MEETING, LocalDate.of(2026, 12, 10), LocalTime.of(14, 0), LocalTime.of(16, 0), null,
            List.of(new AvailableResource(6L, "B-ROOM-01", "B", 4, new BigDecimal("12.00"), null,
                    List.of("จอ TV 55 นิ้ว"), new BigDecimal("240.00"))));

    @Test
    @DisplayName("TC-CAT-H03 /availability สมาชิก → 200 เป็น JSON (ไม่ใช่ toString) เวลาเป็น HH:mm · fixedEquipment เป็นชื่อ")
    void availability_ok() throws Exception {
        when(availabilityService.find(ServiceType.MEETING, LocalDate.of(2026, 12, 10),
                LocalTime.of(14, 0), LocalTime.of(16, 0))).thenReturn(MEETING_14_16);

        mockMvc.perform(get("/availability").header("X-User-Type", "MEMBER")
                        .param("serviceType", "MEETING").param("date", "2026-12-10")
                        .param("start", "14:00").param("end", "16:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceType").value("MEETING"))
                .andExpect(jsonPath("$.date").value("2026-12-10"))
                .andExpect(jsonPath("$.start").value("14:00"))
                .andExpect(jsonPath("$.end").value("16:00"))
                .andExpect(jsonPath("$.resources[0].resourceId").value(6))
                .andExpect(jsonPath("$.resources[0].zoneName").value("B"))
                .andExpect(jsonPath("$.resources[0].fixedEquipment[0]").value("จอ TV 55 นิ้ว"))
                .andExpect(jsonPath("$.resources[0].price").value(240.00));
    }

    @Test
    @DisplayName("TC-CAT-H04 Day Pass ส่งแค่ date (ไม่มี start/end) → ส่ง null ไปที่ service")
    void availability_dayPassWithoutTimes() throws Exception {
        when(availabilityService.find(ServiceType.DAY_PASS, LocalDate.of(2026, 12, 10), null, null))
                .thenReturn(new AvailabilityResponse(ServiceType.DAY_PASS, LocalDate.of(2026, 12, 10),
                        LocalTime.of(8, 0), LocalTime.of(22, 0), 40, List.of()));

        mockMvc.perform(get("/availability").header("X-User-Type", "MEMBER")
                        .param("serviceType", "DAY_PASS").param("date", "2026-12-10"))
                .andExpect(status().isOk());
        verify(availabilityService).find(ServiceType.DAY_PASS, LocalDate.of(2026, 12, 10), null, null);
    }

    @Test
    @DisplayName("TC-CAT-H05 ไม่ login / พนักงาน → 403 (spec ไม่ได้เปิดเป็นสาธารณะเหมือน /services)")
    void availability_memberOnly() throws Exception {
        mockMvc.perform(get("/availability").param("serviceType", "MEETING").param("date", "2026-12-10"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/availability").header("X-User-Type", "STAFF")
                        .param("serviceType", "MEETING").param("date", "2026-12-10"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(availabilityService);
    }

    @Test
    @DisplayName("TC-CAT-H06 ไม่ส่ง serviceType / date ผิดรูป / start ผิดรูป / ประเภทพิมพ์ผิด → 400 ก่อนถึง service")
    void availability_badParams() throws Exception {
        mockMvc.perform(get("/availability").header("X-User-Type", "MEMBER").param("date", "2026-12-10"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/availability").header("X-User-Type", "MEMBER")
                        .param("serviceType", "MEETING").param("date", "10/12/2026"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/availability").header("X-User-Type", "MEMBER")
                        .param("serviceType", "MEETING").param("date", "2026-12-10").param("start", "2pm"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/availability").header("X-User-Type", "MEMBER")
                        .param("serviceType", "MEETNG").param("date", "2026-12-10"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(availabilityService);
    }

    @Test
    @DisplayName("TC-CAT-H07 service ตอบ OUTSIDE_OPENING_HOURS → 400 พร้อม code เดิม")
    void availability_ruleViolation() throws Exception {
        when(availabilityService.find(any(), any(), any(), any())).thenThrow(
                new ApiException(HttpStatus.BAD_REQUEST, "OUTSIDE_OPENING_HOURS", "นอกเวลาทำการ"));

        mockMvc.perform(get("/availability").header("X-User-Type", "MEMBER")
                        .param("serviceType", "MEETING").param("date", "2026-12-10")
                        .param("start", "21:00").param("end", "23:00"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OUTSIDE_OPENING_HOURS"));
    }
}
