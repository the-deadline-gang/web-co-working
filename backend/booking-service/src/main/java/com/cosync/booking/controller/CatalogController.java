package com.cosync.booking.controller;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cosync.booking.dto.availability.AvailabilityResponse;
import com.cosync.booking.dto.rate.RateResponse;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.security.MemberOnly;
import com.cosync.booking.service.AvailabilityService;
import com.cosync.booking.service.RateService;
import org.springframework.web.bind.annotation.RequestParam;



@RestController 
public class CatalogController {
       private final RateService rateService;
      private final AvailabilityService availabilityService;

    public CatalogController(RateService rateService,AvailabilityService availabilityService) {
        this.rateService = rateService;
        this.availabilityService = availabilityService;
    }

    @GetMapping("/services")
    public List<RateResponse> listServices() {
        return rateService.list();
    }
    @GetMapping("/availability")
    @MemberOnly

    public AvailabilityResponse availability(@RequestParam ServiceType serviceType,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                @RequestParam(required = false) @DateTimeFormat(pattern = "HH:mm") LocalTime start,
                                @RequestParam(required = false) @DateTimeFormat(pattern = "HH:mm") LocalTime end
    ) {
        return availabilityService.find(serviceType, date, start, end);
    }
    
    


}
