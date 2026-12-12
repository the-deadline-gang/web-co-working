package com.cosync.wallet.dto.wallet;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record MoneyMoveBatchRequest(

    @NotEmpty(message = "กรุณาระบุรายการอย่างน้อย 1 รายการ")
    @Size(max = 10, message = "ส่งได้ไม่เกิน 10 รายการต่อครั้ง")
    List<@NotNull(message = "รายการต้องไม่เป็นค่าว่าง")
    @Valid MoneyMoveRequest> items
    ) {
}
