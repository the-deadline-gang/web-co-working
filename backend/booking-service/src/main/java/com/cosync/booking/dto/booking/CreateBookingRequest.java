package com.cosync.booking.dto.booking;

import java.time.OffsetDateTime;

import jakarta.validation.constraints.NotNull;

/**
 * POST /bookings (schema CreateBookingRequest)
 * เวลาส่งมาพร้อม offset เช่น "2026-12-10T14:00:00+07:00" จึงรับเป็น OffsetDateTime แล้วแปลงเป็น Instant ใน service
 * Day Pass: ใช้แค่วันที่ของ startAt ส่วนเวลาจริงตั้งเป็นเวลาเปิด-ปิดของวันนั้นเอง (BR-20)
 * กฎเวลาอื่น (ชั่วโมงเต็ม, เวลาทำการ, ล่วงหน้า 30 วัน) ตรวจด้วย BookingRules ใน service
 */
public record CreateBookingRequest(

        @NotNull(message = "กรุณาเลือก resource")
        Long resourceId,

        @NotNull(message = "กรุณาระบุเวลาเริ่ม")
        OffsetDateTime startAt,

        @NotNull(message = "กรุณาระบุเวลาสิ้นสุด")
        OffsetDateTime endAt) {
}
