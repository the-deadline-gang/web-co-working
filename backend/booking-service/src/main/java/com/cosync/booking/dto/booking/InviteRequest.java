package com.cosync.booking.dto.booking;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record InviteRequest(


    @NotBlank(message = "กรุณากรอกอีเมล") 
    @Email 
    String email
) {
    
}
