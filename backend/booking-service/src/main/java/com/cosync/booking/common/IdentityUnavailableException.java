package com.cosync.booking.common;

/**
 * เรียก identity-service ไม่สำเร็จ (ล่ม, timeout, ตอบ 5xx) GlobalExceptionHandler แปลงเป็น 503
 * แยกจาก ApiException ไว้ก่อน เพื่อให้ตอนเรียก wallet ใน B-07 ใช้หลักเดียวกัน (เรื่อง rollback)
 */
public class IdentityUnavailableException extends RuntimeException {

    public IdentityUnavailableException() {
        super("ระบบสมาชิกไม่พร้อมใช้งาน กรุณาลองใหม่อีกครั้ง");
    }
}