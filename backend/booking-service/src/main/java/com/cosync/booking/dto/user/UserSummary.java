package com.cosync.booking.dto.user;

public record UserSummary(
    Long userId, String displayId, String firstName, String lastName
) {}