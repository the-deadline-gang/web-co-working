package com.cosync.booking.dto.booking;

import java.math.BigDecimal;

public  record  CancelPreviewResponse(
    BigDecimal hoursBeforeStart, 
    int refundPct, 
    BigDecimal refundAmount
    
) {}


