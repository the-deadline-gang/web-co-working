package com.cosync.booking.rule;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class PriceCalculator {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private PriceCalculator() {}     // ห้าม new · ใช้แค่ static method

    /**
     * เอาไว้คำนวณราคาที่คิดด้วย ( rate * units ) / discountPct
     * โดยที่จะเช็คว่า unit น้อยกว่า 1 ไหม
     * rate กับ discountPct ห้ามเป็น null
     * @param rate  ราคา
     * @param units จำนวนหน่วย 
     * @param discountPct เปอร์เซ็นต์ส่วนลด
     * @return
     */
    public static BigDecimal calculate(BigDecimal rate, int units, BigDecimal discountPct) { 
        if(units < 1){
              throw  new IllegalArgumentException("unit ต้องไม่น้อยกว่า 1");
        }
        if (rate == null) {
            throw new IllegalArgumentException("rate ต้องไม่เป็น null");
        }
        if (discountPct == null) {
            throw new IllegalArgumentException("discountPct ต้องไม่เป็น null");
        }

        //ราคา = rate × units × (100 − ส่วนลด) ÷ 100
        BigDecimal total = rate.multiply(BigDecimal.valueOf(units)); //rate * unit
        BigDecimal percent = HUNDRED.subtract(discountPct) ; // 100 - discount
        BigDecimal sum =  total.multiply(percent); // total * percent
        sum = sum.divide(HUNDRED).setScale(2, RoundingMode.DOWN); // sum / 100 ปัดเศษลง
        return sum;
    }
}