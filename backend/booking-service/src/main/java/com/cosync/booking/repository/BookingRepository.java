package com.cosync.booking.repository;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.Resource;

public interface BookingRepository extends JpaRepository<Booking, Long> {

    /**
     * ห้องนี้มีการจองที่ยังยึดที่อยู่ และซ้อนกับช่วง [startAt, endAt) หรือไม่ (BR-14)
     * ยึดที่ = CONFIRMED, CHECKED_IN หรือ PENDING_PAYMENT ที่ยังไม่หมดเวลาล็อก (ไม่รอ job)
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
     * ยึดที่ = เงื่อนไขเดียวกับ existsOverlap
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
}