package com.cosync.booking.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.http.HttpStatus;

import com.cosync.booking.dto.booking.BookingPage;
import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.booking.CancelPreviewResponse;
import com.cosync.booking.dto.booking.CreateBookingRequest;
import com.cosync.booking.security.MemberOnly;
import com.cosync.booking.service.BookingService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

@RestController
public class BookingController {

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

  
    @PostMapping("/bookings")
    @MemberOnly
    @ResponseStatus(HttpStatus.CREATED)
    public BookingResponse create(@RequestHeader("X-User-Id") Long userId,
                                  @Valid @RequestBody CreateBookingRequest req) {
        Long id = bookingService.create(userId, req);     // transaction 1: ล็อก > ตรวจ > บันทึก > ปลดล็อก
        return bookingService.get(userId, id);            // transaction 2: ดึงชื่อจาก identity
    }

    /** ใบจองใบเดียว ดูได้เฉพาะเจ้าของหรือผู้ร่วมที่ยังอยู่ คนอื่นได้ 404 */
    @GetMapping("/bookings/{bookingId}")
    @MemberOnly
    public BookingResponse get(@RequestHeader("X-User-Id") Long userId,
                               @PathVariable Long bookingId) {
        return bookingService.get(userId, bookingId);
    }

    @GetMapping("/me/bookings")
    @MemberOnly
    public BookingPage myBookings(@RequestHeader("X-User-Id") Long userId,
                                @RequestParam(defaultValue = "upcoming") String scope,
                                @RequestParam(defaultValue = "0") @Min(0) int page,
                                @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size){

        return bookingService.myBookings(userId, scope, page, size);
    }

    @PostMapping("/bookings/{bookingId}/pay")
    @MemberOnly
    public BookingResponse pay(@RequestHeader("X-User-Id") Long userId, @PathVariable Long bookingId) {
        bookingService.pay(userId, bookingId);
        return bookingService.get(userId, bookingId);
    }

    @PostMapping("/bookings/{bookingId}/extend-hold")
    @MemberOnly
    public BookingResponse extendHold(@RequestHeader("X-User-Id") Long userId, @PathVariable Long bookingId) {
        bookingService.extendHold(userId, bookingId);
        return bookingService.get(userId, bookingId);
    }

    @GetMapping("/bookings/{bookingId}/cancel-preview")
    @MemberOnly
    public CancelPreviewResponse cancelPreview(@RequestHeader("X-User-Id") Long userId, @PathVariable Long bookingId) {
        return bookingService.previewCancel(userId, bookingId);
    }

    @PostMapping("/bookings/{bookingId}/cancel")
    @MemberOnly
    public BookingResponse cancel(@RequestHeader("X-User-Id") Long userId, @PathVariable Long bookingId) {
        bookingService.cancel(userId, bookingId);      
        return bookingService.get(userId, bookingId);  // อ่านใหม่ แล้วส่งกลับ
    }
    
    
}