package com.cosync.booking.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cosync.booking.client.IdentityClient;
import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.ThaiDateRange;
import com.cosync.booking.dto.booking.BookingPage;
import com.cosync.booking.dto.booking.BookingResponse;
import com.cosync.booking.dto.booking.CreateBookingRequest;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.BookingParticipant;
import com.cosync.booking.entity.BookingSetting;
import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.ServiceRate;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.repository.BookingParticipantRepository;
import com.cosync.booking.repository.BookingRepository;
import com.cosync.booking.repository.BookingSettingRepository;
import com.cosync.booking.repository.ResourceRepository;
import com.cosync.booking.repository.ServiceRateRepository;
import com.cosync.booking.rule.BookingRules;
import com.cosync.booking.rule.PriceCalculator;
import com.cosync.booking.rule.SlotViolation;

@Service 
public class BookingService {

    private final BookingRepository bookingRepository;
    private final ResourceRepository resourceRepository;
    private final BookingSettingRepository bookingSettingRepository;
    private final ServiceRateRepository serviceRateRepository;
    private final Clock clock ;
    private final BookingParticipantRepository participantRepository;
    private final IdentityClient identityClient;

    public BookingService(ResourceRepository resourceRepository,BookingSettingRepository bookingSettingRepository,
                          ServiceRateRepository serviceRateRepository, Clock clock, BookingRepository bookingRepository,
                          BookingParticipantRepository participantRepository,IdentityClient identityClient){
        this.resourceRepository = resourceRepository;
        this.bookingSettingRepository = bookingSettingRepository;
        this.serviceRateRepository = serviceRateRepository;
        this.clock = clock ;
        this.bookingRepository = bookingRepository;
        this.participantRepository = participantRepository;
        this.identityClient = identityClient;
    }
    
    /**
     * สร้าง Booking ใหม่ โดยจะมีการเช็คว่า resourceId มีจริงไหม และเช็คว่า resource นั้น active ไหม
     * @param userId id ของ user ที่ทำการจอง
     * @param req คำขอในการสร้าง booking ในรูปแบบ CreateBookingRequest
     * @return คืนเป็น long ของ bookingId ที่สร้างใหม่
     */
    @Transactional
    public Long create(Long userId, CreateBookingRequest req){
        Instant now = clock.instant();
        Resource resource = resourceRepository.findByIdForUpdate(req.resourceId()).orElseThrow(() -> new  ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND","ไม่เจอ "+req.resourceId()));
        if(!resource.isActive()){
            throw new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND","ไม่พบ resource id "+req.resourceId());
        }
        BookingSetting setting = bookingSettingRepository.findById(BookingSetting.SINGLETON_ID).orElseThrow();
        boolean dayPass = resource.getServiceType() == ServiceType.DAY_PASS;
        Instant startAt;
        Instant endAt;
        if (dayPass) {
            LocalDate day = req.startAt().atZoneSameInstant(ThaiDateRange.TH).toLocalDate();
            startAt = BookingRules.atThai(day, setting.getOpenTime());
            endAt   = BookingRules.atThai(day, setting.getCloseTime());
        } else {
            startAt = req.startAt().toInstant();     
            endAt   = req.endAt().toInstant();
        }
        
        
        SlotViolation violation = BookingRules.checkSlot(dayPass, startAt, endAt, now,setting.getOpenTime(), setting.getCloseTime(),setting.getBookAheadDays());   
        if (violation != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, violation.name(), "ไม่สามารถจองได้เนื่องจาก " + violation.name());
        }
        ServiceRate rate = serviceRateRepository.findById(resource.getServiceType()).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND","ไม่พบราคาของ " + resource.getServiceType()));
        if(dayPass){
            if( bookingRepository.countActive(resource, startAt, endAt, now) >= resource.getDailyQuota()){
                throw new ApiException(HttpStatus.CONFLICT, "DAY_PASS_SOLD_OUT", "Day Pass ของวันนี้เต็มแล้ว");
            }
        }else{
           
            if( bookingRepository.existsOverlap(resource, startAt, endAt, now)){
                throw new ApiException(HttpStatus.CONFLICT, "SLOT_TAKEN", "ช่วงเวลานี้ไม่ว่างแล้ว กรุณาเลือกใหม่");
           }
        }

        int units = dayPass ? 1 : BookingRules.hours(startAt, endAt);
        BigDecimal price = PriceCalculator.calculate(rate.getRate(), units, rate.getDiscountPct());
        Booking booking = Booking.hold(userId, resource, startAt, endAt, price, now,  setting.getHoldMinutes());
        bookingRepository.save(booking);
        return booking.getId();
    }

    /**
     * เอาไว้ดึง Booking ที่มี bookingId และ userId ที่ส่งมา โดยจะเช็คว่า userId เป็นเจ้าของ หรือเป็นผู้ร่วมที่ยังไม่ออกจาก booking นี้หรือไม่
     * @param userId id ของ user ที่ต้องการเช็ค
     * @param bookingId id ของ booking ที่ต้องการเช็ค
     * @return ส่งกลับเป็น BookingResponse ที่มีข้อมูลของ booking นั้น
     */
    @Transactional(readOnly = true)
    public BookingResponse get(Long userId, Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId).orElseThrow(BookingService::bookingNotFound);
        List<BookingParticipant> participants = participantRepository.findByBooking(booking);
    
        if (!canView(userId, booking, participants)) {
            throw bookingNotFound();             // เหมือนไม่มีการจองนี้ ไม่บอกว่ามีอยู่จริง
        }
    
        Map<Long, UserSummary> users = identityClient.findUsers(peopleIn(booking, participants));
        return BookingResponse.from(booking, userId, participants, users, Set.of(), clock.instant());
    }

    /**
     * เอาไว้ดึง Booking ของ userId ที่ส่งมา โดยจะมีการเช็คว่า scope เป็น past หรือ upcoming
     * @param userId id ของ user ที่ต้องการเช็ค
     * @param scope เป็น past หรือ upcoming 
     * @param page จำนวนหน้าที่ต้องการดึงข้อมูล
     * @param size จำนวนข้อมูลต่อหน้าที่ต้องการดึง
     * @return ส่งกลับเป็น BookingPage ที่มีข้อมูลของ booking ของ userId นั้น
     */
    @Transactional(readOnly = true)
    public BookingPage myBookings(Long userId, String scope, int page, int size){
        Instant now = clock.instant();
        boolean past = "past".equals(scope);

        Pageable pageable = PageRequest.of(page, size,
                past ? Sort.by("startAt").descending()    
                     : Sort.by("startAt").ascending());    

        Page<Booking> result;
        if (past) {
            result = bookingRepository.findPast(userId, now, pageable);
        } else {
            result = bookingRepository.findUpcoming(userId, now, pageable);
        }

        List<Booking> bookings = result.getContent();
        if (bookings.isEmpty()) {
            return BookingPage.of(result, List.of());
        }
        List<BookingParticipant> participants = participantRepository.findByBookingIn(bookings);
        Map<Long , List <BookingParticipant>> participantsByBookingId = participants.stream().collect(Collectors.groupingBy(p -> p.getBooking().getId()));   
       
        Set<Long> ids = new HashSet<>();
        for (Booking b : bookings) {
           ids.addAll(peopleIn(b, participantsByBookingId.getOrDefault(b.getId(), List.of())));
        }
        Map<Long, UserSummary> users = identityClient.findUsers(ids);    

        List<BookingResponse> items = bookings.stream()
        .map(b -> BookingResponse.from(
                b,
                userId,
                participantsByBookingId.getOrDefault(b.getId(), List.of()),
                users,
                Set.of(),
                now))
        .toList();

        return BookingPage.of(result, items);
    }
            
    // ---------- helper ----------
    
    /**
     * จะเอา id ของ user มาเช็คว่าเป็นเจ้าของ หรือเป็นผู้ร่วมที่ยังไม่ออกจาก booking นี้หรือไม่
     * @param userId id ของ user ที่ต้องการเช็ค
     * @param booking   การจองที่ต้องการเช็ค
     * @param participants ผู้ร่วมทั้งหมดของการจองนี้ (ที่ออกไปแล้วจะถูกกรองทิ้งในนี้)
     * @return true ถ้าเป็นเจ้าของ หรือเป็นผู้ร่วมที่ยังไม่ออก, false ถ้าไม่ใช่ทั้งสอง
     */
    private static boolean canView(Long userId, Booking booking, List<BookingParticipant> participants) {
        boolean owner = booking.getUserId().equals(userId);
        boolean activeParticipant = participants.stream()
                .anyMatch(p -> p.isActive() && p.getUserId().equals(userId));
        return owner || activeParticipant;
    }
    
   
    /**
     * เอาไว้ดึง id ของ user ทั้งหมดที่เกี่ยวข้องกับ booking นี้ จะคืนเป็น Set เพราะจะได้ไม่ซ้ำกัน
     * @param booking การจองที่ต้องการเช็ค
     * @param participants ผู้ร่วมทั้งหมดของการจองนี้ (ที่ออกไปแล้วจะถูกกรองทิ้งในนี้)
     * @return Set ของ userId ทั้งหมดที่เกี่ยวข้องกับ booking นี้
     */
    private static Set<Long> peopleIn(Booking booking, List<BookingParticipant> participants) {
        Set<Long> ids = new HashSet<>();
        ids.add(booking.getUserId());
        participants.stream()
                .filter(BookingParticipant::isActive)
                .forEach(p -> ids.add(p.getUserId()));
        return ids;
    }
    
    /** ใช้ทั้ง "ไม่มีเลขนี้" และ "ไม่ใช่ของคุณ" ให้ข้อความเหมือนกันทุกตัวอักษร */
    private static ApiException bookingNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "ไม่พบการจองนี้");
    }
}
