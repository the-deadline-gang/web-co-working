package com.cosync.booking.dto.booking;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.BookingParticipant;
import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.enumtype.BookingStatus;
import com.cosync.booking.entity.enumtype.ServiceType;

/**
 * ใบจอง 1 ใบ (schema Booking) ใช้ทั้ง POST /bookings, GET /bookings/{id} และ GET /me/bookings
 *
 * @param displayId  "BK-000192" สร้างจาก bookingId
 * @param status     สถานะที่ผู้ใช้ควรเห็น: PENDING_PAYMENT ที่เลย holdUntil แล้วแสดงเป็น EXPIRED ทันที (ไม่รอ job, ข้อ 7.2)
 * @param myRole     คนที่เรียกดูเป็นเจ้าของหรือผู้ร่วมใช้
 * @param owner      ชื่อเจ้าของจาก identity · null ถ้า identity ไม่พบ id นั้น
 * @param holdUntil  มีค่าเฉพาะตอน PENDING_PAYMENT (หน้าบ้านใช้นับถอยหลัง) · สถานะอื่นเป็น null
 * @param participants เฉพาะผู้ร่วมที่ยังไม่ออก (left_at เป็น null) · ไม่รวมเจ้าของ
 */
public record BookingResponse(
        Long bookingId,
        String displayId,
        BookingStatus status,
        Role myRole,
        UserSummary owner,
        ResourceInfo resource,
        Instant startAt,
        Instant endAt,
        BigDecimal price,
        Instant holdUntil,
        boolean holdExtended,
        List<ParticipantInfo> participants,
        Instant cancelledAt,
        BigDecimal refundAmount,
        Instant createdAt) {

    /** บทบาทของคนที่เรียกดูใบจองนี้ */
    public enum Role { OWNER, PARTICIPANT }

    /** resource ย่อ: แค่พอแสดงในใบจอง */
    public record ResourceInfo(Long resourceId, String code, ServiceType serviceType, int capacity) {

        static ResourceInfo from(Resource r) {
            return new ResourceInfo(r.getId(), r.getCode(), r.getServiceType(), r.getCapacity());
        }
    }

    /**
     * ผู้ร่วมใช้ 1 คน
     *
     * @param user      ชื่อจาก identity · null ถ้า identity ไม่พบ
     * @param checkedIn เคยสแกนเข้าแล้วหรือยัง (ข้อมูลจาก access_log ใน B-11 · ก่อนหน้านั้นเป็น false เสมอ)
     */
    public record ParticipantInfo(UserSummary user, Instant invitedAt, boolean checkedIn) {
    }

    /**
     * ประกอบใบจองจาก entity + ข้อมูลที่ service เตรียมไว้
     *
     * @param b                 การจอง
     * @param viewerId          userId ของคนที่เรียกดู (ใช้ตัดสิน myRole)
     * @param participants      ผู้ร่วมทั้งหมดของการจองนี้ (ที่ออกไปแล้วจะถูกกรองทิ้งในนี้)
     * @param users             ชื่อจาก IdentityClient.findUsers (key = userId)
     * @param checkedInUserIds  userId ที่สแกนเข้าแล้ว · ส่ง Set.of() ไปก่อนจนกว่าจะมี B-11
     * @param now               clock.instant() ใช้ตัดสินว่าการล็อกหมดเวลาแล้วหรือยัง
     */
    public static BookingResponse from(Booking b, Long viewerId, List<BookingParticipant> participants,
                                       Map<Long, UserSummary> users, Set<Long> checkedInUserIds, Instant now) {
        boolean pending = b.getStatus() == BookingStatus.PENDING_PAYMENT;
        boolean holdExpired = pending && !b.getHoldUntil().isAfter(now);

        BookingStatus shownStatus = holdExpired ? BookingStatus.EXPIRED : b.getStatus();
        Instant shownHoldUntil = (pending && !holdExpired) ? b.getHoldUntil() : null;
        Role role = b.getUserId().equals(viewerId) ? Role.OWNER : Role.PARTICIPANT;

        List<ParticipantInfo> activeParticipants = participants.stream()
                .filter(BookingParticipant::isActive)
                .map(p -> new ParticipantInfo(users.get(p.getUserId()), p.getInvitedAt(),
                        checkedInUserIds.contains(p.getUserId())))
                .toList();

        return new BookingResponse(
                b.getId(),
                "BK-%06d".formatted(b.getId()),
                shownStatus,
                role,
                users.get(b.getUserId()),
                ResourceInfo.from(b.getResource()),
                b.getStartAt(),
                b.getEndAt(),
                b.getPrice(),
                shownHoldUntil,
                b.isHoldExtended(),
                activeParticipants,
                b.getCancelledAt(),
                b.getRefundAmount(),
                b.getCreatedAt());
    }
}
