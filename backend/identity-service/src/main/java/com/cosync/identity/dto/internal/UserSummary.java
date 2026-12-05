package com.cosync.identity.dto.internal;

import com.cosync.identity.entity.User;

public record UserSummary(

    Long userId,
    String displayId,
    String firstName,
    String lastName
) {
    public static UserSummary from(User u) {
        return new UserSummary(
            u.getId(),
            "U-%06d".formatted(u.getId()),
            u.getFirstName(),
            u.getLastName()
        );
    }
}
