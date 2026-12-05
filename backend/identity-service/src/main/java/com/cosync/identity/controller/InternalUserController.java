package com.cosync.identity.controller;

import org.springframework.web.bind.annotation.RestController;

import com.cosync.identity.dto.internal.UserSummary;
import com.cosync.identity.service.InternalUserService;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;


@RestController 
@RequestMapping("/internal/users")
public class InternalUserController {
    private final InternalUserService internalUserService;

    public  InternalUserController(InternalUserService internalUserService) {
        this.internalUserService = internalUserService;
    }

    @GetMapping("/by-email")
    public UserSummary getUserByEmail(@RequestParam String email) {
        return internalUserService.byEmail(email);
    }

    @GetMapping 
    public List<UserSummary> getUsersByIds(@RequestParam List<Long> ids) {
        return internalUserService.byIds(ids);
    }
    
    
}
