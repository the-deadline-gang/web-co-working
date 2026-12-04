package com.cosync.booking.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.ThaiDateRange;
import com.cosync.booking.dto.availability.AvailabilityResponse;
import com.cosync.booking.dto.availability.AvailabilityResponse.AvailableResource;
import com.cosync.booking.entity.BookingSetting;
import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.ServiceRate;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.repository.BookingRepository;
import com.cosync.booking.repository.BookingSettingRepository;
import com.cosync.booking.repository.EquipmentRepository;
import com.cosync.booking.repository.ResourceRepository;
import com.cosync.booking.repository.ServiceRateRepository;
import com.cosync.booking.rule.BookingRules;
import com.cosync.booking.rule.PriceCalculator;
import com.cosync.booking.rule.SlotViolation;

@Service 
public class AvailabilityService {
    
    private final ResourceRepository resourceRepository;
    private final BookingRepository bookingRepository;
    private final BookingSettingRepository bookingSettingRepository;
    private final ServiceRateRepository serviceRateRepository;
    private final EquipmentRepository equipmentRepository;
    private final Clock clock;
    public AvailabilityService(BookingRepository bookingRepository, ResourceRepository resourceRepository,BookingSettingRepository bookingSettingRepository,ServiceRateRepository serviceRateRepository,EquipmentRepository equipmentRepository, Clock clock){
        this.clock = clock;
       this.serviceRateRepository = serviceRateRepository;
       this.bookingSettingRepository = bookingSettingRepository;
       this.bookingRepository = bookingRepository;
       this.resourceRepository = resourceRepository;
       this.equipmentRepository = equipmentRepository;
    
    }

   @Transactional(readOnly = true)
    public AvailabilityResponse find(ServiceType serviceType, LocalDate date, LocalTime start, LocalTime end){
        Instant now = clock.instant();
        BookingSetting setting = bookingSettingRepository.findById(BookingSetting.SINGLETON_ID).orElseThrow();
        boolean dayPass = serviceType == ServiceType.DAY_PASS;
      
        // Day Pass ใช้เวลาเปิด-ปิดของวันนั้นเสมอ (BR-20) ไม่สนค่าที่ส่งมา
        LocalTime from = dayPass ? setting.getOpenTime() : start;                 
        LocalTime to = dayPass ? setting.getCloseTime() : end;                   
        
        if (from == null || to == null) {                                        
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "ต้องระบุ start และ end");
        }
    
        Instant startAt = date.atTime(from).atZone(ThaiDateRange.TH).toInstant(); 
        Instant endAt = date.atTime(to).atZone(ThaiDateRange.TH).toInstant();   

        // Day Pass ของวันนี้ซื้อได้จนถึงเวลาปิด: ถ้าปิดไปแล้ว (หรือเป็นวันที่ผ่านมาแล้ว) 
        if (dayPass && !endAt.isAfter(now)) {                                    
            throw new ApiException(HttpStatus.BAD_REQUEST, "DATE_IN_PAST", "วันนี้ปิดทำการแล้ว");
        }
        // ยังไม่ปิด  ให้ BookingRules ถือว่า "ตอนนี้" ไม่เกินเวลาเปิด 
        Instant checkNow = (dayPass && now.isAfter(startAt)) ? startAt : now;    

        SlotViolation violation = BookingRules.check(startAt, endAt, checkNow, setting.getOpenTime(), setting.getCloseTime(), setting.getBookAheadDays());
        if (violation != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, violation.name(), "ไม่สามารถจองได้เนื่องจาก " + violation.name());
        }
        Optional<ServiceRate> rate = serviceRateRepository.findById(serviceType);
        if (rate.isEmpty()) {
            return new AvailabilityResponse(serviceType, date, from, to, null, List.of()); 
        }
        List<Resource> resources = resourceRepository.findByServiceTypeAndActiveTrue(serviceType);

        // ราคา: ทุกห้องในประเภทเดียวกันราคาเท่ากัน คิดครั้งเดียวก่อนเข้า stream
        ServiceRate serviceRate = rate.get();                    
      
        int units = dayPass ? 1 : BookingRules.hours(startAt, endAt);
        BigDecimal price = PriceCalculator.calculate(serviceRate.getRate(), units, serviceRate.getDiscountPct());

         // Day Pass: นับว่าขายไปกี่ใบแล้ว แทนการเช็คซ้อน (BR-12)
        if (dayPass) {                                                            // ← ใหม่ทั้งก้อน
            List<AvailableResource> available = new ArrayList<>();
            int totalRemaining = 0;
            for (Resource r : resources) {
                long sold = bookingRepository.countActive(r, startAt, endAt, now);
                int remaining = r.getDailyQuota() - (int) sold;
                if (remaining > 0) {
                    available.add(toAvailable(r, price));
                    totalRemaining += remaining;
                }
            }
            return new AvailabilityResponse(serviceType, date, from, to, totalRemaining, available);
        }
        // ตัดห้องที่ซ้อน แล้วแปลงเป็น AvailableResource
        List<AvailableResource> available = resources.stream()
        .filter(r -> !bookingRepository.existsOverlap(r, startAt, endAt, now))   // ← เปลี่ยน: ลบ "dayPass ||" ออก
        .map(r -> toAvailable(r, price))
        .toList();

       return new AvailabilityResponse(serviceType, date, from, to, null, available);   // ← เปลี่ยน start,end → from,to
    }

     private AvailableResource toAvailable(Resource r, BigDecimal price) {
        List<String> fixedEquipment = equipmentRepository.findByResource(r).stream()
                .map(e -> e.getEquipmentType().getName())
                .toList();
    
        return new AvailableResource(
                r.getId(), r.getCode(), r.getZone().getName(),
                r.getCapacity(), r.getSizeSqm(), r.getImageUrl(),
                fixedEquipment, price);
    }


}
