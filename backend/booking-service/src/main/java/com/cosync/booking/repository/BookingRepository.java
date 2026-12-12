package com.cosync.booking.repository;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.Resource;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;

/**
 * "ยังยึดที่" (active) ใช้เงื่อนไขเดียวกันทุก query:
 * CONFIRMED, CHECKED_IN หรือ PENDING_PAYMENT ที่ยังไม่หมดเวลาล็อก (เช็คเวลาเอง ไม่รอ job ข้อ 7.2)
 */
public interface BookingRepository extends JpaRepository<Booking, Long> {

    /**
     * ห้องนี้มีการจองที่ยังยึดที่อยู่ และซ้อนกับช่วง [startAt, endAt) หรือไม่ (BR-14)
     */
    @Query("""
            SELECT COUNT(b) > 0 FROM Booking b
            WHERE b.resource = :resource
              AND b.startAt < :endAt
              AND b.endAt > :startAt
              AND (b.status IN (com.cosync.booking.entity.enumtype.BookingStatus.CONFIRMED,
                                com.cosync.booking.entity.enumtype.BookingStatus.CHECKED_IN)
                   OR (b.status = com.cosync.booking.entity.enumtype.BookingStatus.PENDING_PAYMENT
                       AND b.holdUntil > :now))
            """)
    boolean existsOverlap(@Param("resource") Resource resource,
                          @Param("startAt") Instant startAt,
                          @Param("endAt") Instant endAt,
                          @Param("now") Instant now);

    /**
     * นับการจองที่ยังยึดที่อยู่ของ resource นี้ในช่วง [startAt, endAt) ใช้นับ Day Pass ที่ขายไปแล้วของวันนั้น (BR-12)
     */
    @Query("""
            SELECT COUNT(b) FROM Booking b
            WHERE b.resource = :resource
              AND b.startAt < :endAt
              AND b.endAt > :startAt
              AND (b.status IN (com.cosync.booking.entity.enumtype.BookingStatus.CONFIRMED,
                                com.cosync.booking.entity.enumtype.BookingStatus.CHECKED_IN)
                   OR (b.status = com.cosync.booking.entity.enumtype.BookingStatus.PENDING_PAYMENT
                       AND b.holdUntil > :now))
            """)
    long countActive(@Param("resource") Resource resource,
                     @Param("startAt") Instant startAt,
                     @Param("endAt") Instant endAt,
                     @Param("now") Instant now);

    /**
     * การจองของฉันที่ "กำลังจะมาถึง" (GET /me/bookings?scope=upcoming)
     * ของฉัน = เป็นเจ้าของ หรือเป็นผู้ร่วมที่ยังไม่ออก (left_at เป็น null)
     * กำลังจะมาถึง = ยังไม่จบ (end_at > now รวมที่กำลังใช้อยู่ตอนนี้) และยังยึดที่อยู่
     * ลำดับ / หน้า มาจาก Pageable (service ส่ง Sort startAt ASC)
     */
    @Query("""
            SELECT b FROM Booking b
            WHERE (b.userId = :userId
                   OR EXISTS (SELECT 1 FROM BookingParticipant p
                              WHERE p.booking = b AND p.id.userId = :userId AND p.leftAt IS NULL))
              AND b.endAt > :now
              AND (b.status IN (com.cosync.booking.entity.enumtype.BookingStatus.CONFIRMED,
                                com.cosync.booking.entity.enumtype.BookingStatus.CHECKED_IN)
                   OR (b.status = com.cosync.booking.entity.enumtype.BookingStatus.PENDING_PAYMENT
                       AND b.holdUntil > :now))
            """)
    Page<Booking> findUpcoming(@Param("userId") Long userId,
                               @Param("now") Instant now,
                               Pageable pageable);

    /**
     * การจองของฉันที่ "ผ่านไปแล้ว" (GET /me/bookings?scope=past) = ทุกใบของฉันที่ไม่ใช่ upcoming
     * เช่น จบแล้ว, ยกเลิก, หมดเวลาล็อก (รวม PENDING ที่หมดเวลาแต่ job ยังไม่มาเปลี่ยน), no-show
     * ลำดับ / หน้า มาจาก Pageable (service ส่ง Sort startAt DESC)
     */
    @Query("""
            SELECT b FROM Booking b
            WHERE (b.userId = :userId
                   OR EXISTS (SELECT 1 FROM BookingParticipant p
                              WHERE p.booking = b AND p.id.userId = :userId AND p.leftAt IS NULL))
              AND NOT (b.endAt > :now
                       AND (b.status IN (com.cosync.booking.entity.enumtype.BookingStatus.CONFIRMED,
                                         com.cosync.booking.entity.enumtype.BookingStatus.CHECKED_IN)
                            OR (b.status = com.cosync.booking.entity.enumtype.BookingStatus.PENDING_PAYMENT
                                AND b.holdUntil > :now)))
            """)
    Page<Booking> findPast(@Param("userId") Long userId,
                           @Param("now") Instant now,
                           Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints({
        // รอคิวล็อกสูงสุด 3 วินาที (3000 ms) ถ้าเกินจะโยน LockTimeoutException
        @QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000") 
    })
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> findByIdForUpdate(@Param("id") Long id);
}
