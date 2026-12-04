package com.cosync.booking.rule;

import java.math.BigDecimal;

import com.cosync.booking.entity.enumtype.EquipmentStatus;
import com.cosync.booking.entity.enumtype.LoanResult;

public record Assessment(int drop, LoanResult result, BigDecimal depositRefund, EquipmentStatus equipmentStatusAfter) {

}
    

