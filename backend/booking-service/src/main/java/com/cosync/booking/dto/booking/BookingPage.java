package com.cosync.booking.dto.booking;

import java.util.List;

import org.springframework.data.domain.Page;

/**
 * GET /me/bookings (schema BookingPage)
 *
 * @param page       เลขหน้า เริ่มที่ 0
 * @param totalItems จำนวนการจองทั้งหมดที่ตรงเงื่อนไข (ทุกหน้ารวมกัน) ใช้คำนวณจำนวนหน้าที่หน้าบ้าน
 */
public record BookingPage(List<BookingResponse> items, int page, int size, long totalItems) {

    /**
     * สร้างจากผล query แบบแบ่งหน้า + รายการที่แปลงเป็น BookingResponse แล้ว
     * (แยก items ออกมาเพราะต้องเติมชื่อจาก identity ก่อน แปลงใน Page ตรงๆ ไม่ได้)
     */
    public static BookingPage of(Page<?> result, List<BookingResponse> items) {
        return new BookingPage(items, result.getNumber(), result.getSize(), result.getTotalElements());
    }
}
