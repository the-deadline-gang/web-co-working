package com.cosync.booking.rule;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

import com.cosync.booking.common.ThaiDateRange;

public final class BookingRules {
    
    private BookingRules(){}


    /**
     * เป็นการเช็คช่วงเวลาต่างๆว่าถูกต้องไหม
     * @param startAt เวลาที่เริ่มจอง
     * @param endAt เวลาที่สิ้นสุดการจอง
     * @param now เวลา ปัจจุบัน
     * @param openTime เวลาเปิด
     * @param closeTime เวลาปิด
     * @param bookAheadDays จองล่วงหน้าได้กี่วัน
     * @return ส่งเป็น null ไปเท่ากับผ่่าน
     */
    public static SlotViolation check(Instant startAt, Instant endAt, Instant now, LocalTime openTime, LocalTime closeTime, int bookAheadDays){
                                    
        if(!startAt.equals(startAt.truncatedTo(ChronoUnit.HOURS))){
            return SlotViolation.INVALID_TIME_RANGE;
        } 
        if(!endAt.equals(endAt.truncatedTo(ChronoUnit.HOURS))){
            return SlotViolation.INVALID_TIME_RANGE;
        } 

        if (!endAt.isAfter(startAt)) {
            return SlotViolation.INVALID_TIME_RANGE;
        }
        if (startAt.isBefore(now)) {
            return SlotViolation.DATE_IN_PAST;
        }
        ZonedDateTime s = startAt.atZone(ThaiDateRange.TH);
        ZonedDateTime e = endAt.atZone(ThaiDateRange.TH);
        if(!s.toLocalDate().equals(e.toLocalDate())){
            return SlotViolation.OUTSIDE_OPENING_HOURS;
        }
        if (s.toLocalTime().isBefore(openTime)) {
            return SlotViolation.OUTSIDE_OPENING_HOURS;
        }
        

        if (e.toLocalTime().isAfter(closeTime)) {
            return SlotViolation.OUTSIDE_OPENING_HOURS;
        }

        LocalDate today     = now.atZone(ThaiDateRange.TH).toLocalDate();  
        LocalDate lastDay   = today.plusDays(bookAheadDays);               
        LocalDate startDate = s.toLocalDate();                            

        if(startDate.isAfter(lastDay)){
            return SlotViolation.BOOK_AHEAD_LIMIT;
        }
         return null;                                  
    }

    /**
     * คำนวณเวลาเริ่มกับจบว่าเป็นกี่ชม.
     * @param startAt เวลาที่เริ่ม 
     * @param endAt เวลาที่จบ
     * @return ส่งกลับไปเป็นตัวเลข ชม
     */
    public static int hours(Instant startAt, Instant endAt) {
        return Math.toIntExact(Duration.between(startAt, endAt).toHours());
    }
}
