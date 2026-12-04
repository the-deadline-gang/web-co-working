package com.cosync.booking.dto.availability;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import com.cosync.booking.entity.enumtype.ServiceType;
import com.fasterxml.jackson.annotation.JsonFormat;

/**
 * ผลของ GET /availability (schema Availability ใน booking.yaml)
 * มีเฉพาะ resource ที่ว่างจริงในช่วงที่ขอ พร้อมราคาที่คำนวณแล้ว
 *
 * @param start            เวลาเริ่ม (DAY_PASS = เวลาเปิด) ออกเป็น "14:00"
 * @param end              เวลาจบ (DAY_PASS = เวลาปิด) ออกเป็น "16:00"
 * @param dayPassRemaining Day Pass เหลืออีกกี่ที่ · ประเภทอื่นเป็น null
 * @param resources        resource ที่ว่าง (ว่าง = ไม่มีห้องว่าง หรือประเภทนี้ยังไม่ได้ตั้งราคา)
 */
public record AvailabilityResponse(
        ServiceType serviceType,
        LocalDate date,
        @JsonFormat(pattern = "HH:mm") LocalTime start,
        @JsonFormat(pattern = "HH:mm") LocalTime end,
        Integer dayPassRemaining,
        List<AvailableResource> resources) {

    /**
     * resource 1 ตัวที่จองได้
     *
     * @param fixedEquipment ชื่ออุปกรณ์ประจำห้อง เช่น "จอ TV 55 นิ้ว" (เป็นแค่ชื่อ ไม่ใช่ EquipmentResponse)
     * @param price          ราคาทั้งช่วงที่ขอ (rate × ชั่วโมง × ส่วนลด ปัดลง)
     */
    public record AvailableResource(
            Long resourceId,
            String code,
            String zoneName,
            int capacity,
            BigDecimal sizeSqm,
            String imageUrl,
            List<String> fixedEquipment,
            BigDecimal price) {
    }
}
