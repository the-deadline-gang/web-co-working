package com.cosync.booking.rule;

import java.math.BigDecimal;

import com.cosync.booking.entity.enumtype.EquipmentStatus;
import com.cosync.booking.entity.enumtype.LoanResult;

public final class LoanAssessment {
    
    private  LoanAssessment(){}

    /**
     * เอาไว้เช็คว่าอุปกรณ์คะแนนความสมบูรณ์ก่อนหน้ากับหลังเหลือเท่าไหร่ ต้องคิดเงินไหม ถ้าคิดคิดเป็นกี่ percent  และก็บอกว่า status ของอุปกรณ์นี้ควรเป็นอะไรตามคะแนน
     * @param conditionBefore คะแนนก่อนยืม
     * @param conditionAfter คะแนนหลังยืม
     * @param unusable ใช้งานได้ไหม (true = ใช้งานไม่ได้)
     * @param deposit เงินมัดจำเท่าไหร่
     * @return ส่งกลับแบบ Assessment  
     */
    public static Assessment assess(int conditionBefore, int conditionAfter, boolean unusable, BigDecimal deposit){
        if (conditionBefore > 10 || conditionAfter > 10) {
            throw new IllegalArgumentException("ใส่คะแนนมาเกิน 10");
        }
        if (conditionBefore < 1 || conditionAfter < 1) {
            throw new IllegalArgumentException("ใส่คะแนนมาน้อยกว่า 1 ");
        }
        LoanResult result;
        EquipmentStatus  statusAfter;
        int percent ;
        int drop = conditionBefore - conditionAfter;
        if (unusable || drop >= 5) {
            result = LoanResult.MAJOR;
            statusAfter = EquipmentStatus.MAINTENANCE;
            percent = 0;
        }else if (drop >= 2){
            result = LoanResult.MINOR;
            statusAfter = EquipmentStatus.AVAILABLE;
            percent = 50;
        }else{
            result = LoanResult.NORMAL;
            statusAfter = EquipmentStatus.AVAILABLE;
            percent = 100;
        }    
        BigDecimal sum = RefundPolicy.refundAmount(deposit, percent);
        return new Assessment(drop, result, sum, statusAfter);
    }
}

