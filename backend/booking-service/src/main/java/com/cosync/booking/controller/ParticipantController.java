package com.cosync.booking.controller;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.booking.InviteRequest;
import com.cosync.booking.security.MemberOnly;
import com.cosync.booking.service.BookingService;

import jakarta.validation.Valid;

@RestController
public class ParticipantController {

    private final BookingService bookingService;

    public ParticipantController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    /** เจ้าของเชิญผู้ร่วมใช้ด้วยอีเมล (BR-18) */
    @PostMapping("/bookings/{bookingId}/participants")
    @MemberOnly
    @ResponseStatus(HttpStatus.CREATED)
    public BookingResponse.ParticipantInfo invite(@RequestHeader("X-User-Id") Long userId,
                                                  @PathVariable Long bookingId,
                                                  @Valid @RequestBody InviteRequest req) {
        return bookingService.invite(userId, bookingId, req.email());
    }

    /** เจ้าของลบผู้ร่วมใช้ (ก่อนเวลาเริ่มเท่านั้น) userId ใน path คือคนที่จะถูกลบ ไม่ใช่คนเรียก */
    @DeleteMapping("/bookings/{bookingId}/participants/{userId}")
    @MemberOnly
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@RequestHeader("X-User-Id") Long ownerId,
                       @PathVariable Long bookingId,
                       @PathVariable Long userId) {
        bookingService.removeParticipant(ownerId, bookingId, userId);
    }

    /** ผู้ร่วมใช้ขอออกจากการจองเอง */
    @PostMapping("/bookings/{bookingId}/leave")
    @MemberOnly
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@RequestHeader("X-User-Id") Long userId,
                      @PathVariable Long bookingId) {
        bookingService.leave(userId, bookingId);
    }
}