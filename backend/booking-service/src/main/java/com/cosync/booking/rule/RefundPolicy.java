package com.cosync.booking.rule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;

public final class RefundPolicy {
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private  RefundPolicy(){}

    /**
     * เอาไว้หา percent โดยคำนวณจาก ระยะเวลาเริ่มต้นเช็คว่ามันเกินเวลาหรือไหม
     * @param beforeStart เวลาที่เริ่ม
     * @param fullHours จำนวนเวลาเต็ม
     * @param halfHours จำนวนเวลาครึ่ง
     * @return ส่งกลับเป็นแบบ int  ที่เป็น percent
     */
    public static int percentFor(Duration beforeStart, int fullHours, int halfHours) {  // 100 / 50 / 0
           
            if (beforeStart == null || beforeStart.isNegative()) {
                return 0;
            }
            Duration fullDuration = Duration.ofHours(fullHours);
            Duration halfDuration = Duration.ofHours(halfHours);
    
         
            if (beforeStart.compareTo(fullDuration) >= 0) {
                return 100;
            } 
        
            else if (beforeStart.compareTo(halfDuration) >= 0) {
                return 50;
            } 
         
            else {
                return 0;
            }
       
    }      

    /**
     * เอาไว้หาว่าจากราคาเต็มคิดเป็น percent คิดเป็นเท่าไหร่
     * @param price ราคาเต็ม
     * @param percent กี่ percent
     * @return ส่งกลับไปเป็นแบบราคาที่คิดออกมาจาก percent แล้ว
     */
    public static BigDecimal refundAmount(BigDecimal price, int percent) { // price × % ÷ 100 ปัดลง
        BigDecimal sum =  price.multiply(BigDecimal.valueOf(percent)); // price * percent
        sum = sum.divide(HUNDRED).setScale(2, RoundingMode.DOWN); // sum / 100 ปัดเศษลง
        return sum;

    }     
    
}
 