package com.cosync.booking.service;

import com.cosync.booking.client.WalletClient;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import com.cosync.booking.dto.booking.CancelPreviewResponse;
import com.cosync.booking.dto.booking.CreateBookingRequest;
import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.BookingParticipant;
import com.cosync.booking.entity.BookingParticipantId;
import com.cosync.booking.entity.BookingSetting;
import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.ServiceRate;
import com.cosync.booking.entity.enumtype.BookingStatus;
import com.cosync.booking.entity.enumtype.ServiceType;
import com.cosync.booking.repository.BookingParticipantRepository;
import com.cosync.booking.repository.BookingRepository;
import com.cosync.booking.repository.BookingSettingRepository;
import com.cosync.booking.repository.ResourceRepository;
import com.cosync.booking.repository.ServiceRateRepository;
import com.cosync.booking.rule.BookingRules;
import com.cosync.booking.rule.PriceCalculator;
import com.cosync.booking.rule.RefundPolicy;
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
    private final WalletClient walletClient;
    private static final Set<ServiceType> ROOM_TYPES = Set.of(ServiceType.MEETING, ServiceType.STUDIO, ServiceType.GAME);


    public BookingService(ResourceRepository resourceRepository,BookingSettingRepository bookingSettingRepository,
                          ServiceRateRepository serviceRateRepository, Clock clock, BookingRepository bookingRepository,
                          BookingParticipantRepository participantRepository,IdentityClient identityClient, WalletClient walletClient){
        this.resourceRepository = resourceRepository;
        this.bookingSettingRepository = bookingSettingRepository;
        this.serviceRateRepository = serviceRateRepository;
        this.clock = clock ;
        this.bookingRepository = bookingRepository;
        this.participantRepository = participantRepository;
        this.identityClient = identityClient;
        this.walletClient = walletClient; 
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

    /**
     * เจ้าของเชิญเพื่อนเข้าการจองห้อง (BR-18)
     * @param ownerId id ของคนเรียก (ต้องเป็นเจ้าของ)
     * @param bookingId การจองที่ต้องการเชิญเข้า
     * @param email อีเมลของคนที่ถูกเชิญ (ต้องมีบัญชีแล้ว)
     * @return ข้อมูลผู้ร่วมที่เพิ่งถูกเพิ่ม
     */
    @Transactional
    public BookingResponse.ParticipantInfo invite(Long ownerId, Long bookingId, String email) {
        Instant now = clock.instant();

        Booking booking = loadOwnedBookingForUpdate(ownerId, bookingId);   // 404 / 403
        requireRoom(booking);                                              // 409 PARTICIPANTS_NOT_ALLOWED
        requirePaidAndActive(booking);                                     // 409 BOOKING_NOT_PAID / INVALID_STATE
        requireNotStarted(booking, now);                                   // 409 BOOKING_STARTED

        UserSummary invitee = identityClient.findByEmail(email);           // 404 USER_NOT_FOUND
        if (invitee.userId().equals(ownerId)) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_INVITE_SELF", "ไม่สามารถเชิญอีเมลของตัวเองได้");
        }

        Optional<BookingParticipant> existing =
                participantRepository.findById(new BookingParticipantId(bookingId, invitee.userId()));
        if (existing.isPresent() && existing.get().isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_PARTICIPANT", "เป็นผู้ร่วมใช้ของการจองนี้อยู่แล้ว");
        }

        // เจ้าของนับเป็น 1 คน จึงเชิญได้ไม่เกิน ความจุ - 1
        long activeCount = participantRepository.countByBookingAndLeftAtIsNull(booking);
        if (activeCount >= booking.getResource().getCapacity() - 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CAPACITY_FULL", "ห้องนี้เต็มแล้ว ไม่สามารถเชิญเพิ่มได้");
        }

        BookingParticipant participant;
        if (existing.isPresent()) {
            participant = existing.get();
            participant.rejoin(now);                  // เคยออกไปแล้ว เชิญกลับ (ล้าง leftAt)
        } else {
            participant = participantRepository.save(new BookingParticipant(booking, invitee.userId(), now));
        }

        return new BookingResponse.ParticipantInfo(invitee, participant.getInvitedAt(), false);
    }

    /**
     * เจ้าของลบผู้ร่วมใช้ออกจากการจอง (ทำได้ก่อนเวลาเริ่มเท่านั้น)
     * ไม่ลบแถวจริง แค่ตั้ง leftAt เพื่อให้รู้ว่าใครเคยอยู่ และเชิญกลับได้ภายหลัง
     * @param ownerId id ของคนเรียก (ต้องเป็นเจ้าของ)
     * @param bookingId การจองที่ต้องการลบผู้ร่วมออก
     * @param userId id ของคนที่จะถูกลบ (ไม่ใช่คนเรียก)
     */
    @Transactional
    public void removeParticipant(Long ownerId, Long bookingId, Long userId) {
        Instant now = clock.instant();

        Booking booking = loadOwnedBookingForUpdate(ownerId, bookingId);   // 404 / 403
        requireNotStarted(booking, now);                                   // 409 BOOKING_STARTED

        BookingParticipant participant = findActiveParticipant(bookingId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PARTICIPANT_NOT_FOUND",
                        "ไม่พบผู้ร่วมใช้คนนี้ในการจองนี้"));

        participant.leave(now);
    }

    /**
     * ผู้ร่วมใช้ขอออกจากการจองเอง ทำได้ทุกเวลา (ไม่เพิ่มสิทธิ์ให้ใคร จึงไม่ต้องเช็คเวลาเริ่ม)
     * เจ้าของกดจะได้ 404 เพราะเจ้าของไม่มีแถวใน booking_participant
     * @param userId id ของคนที่ขอออก
     * @param bookingId การจองที่ต้องการออก
     */
    @Transactional
    public void leave(Long userId, Long bookingId) {
        BookingParticipant participant = findActiveParticipant(bookingId, userId)
                .orElseThrow(BookingService::bookingNotFound);      // คนนอก / เจ้าของ / ออกไปแล้ว  404 เหมือนไม่มีใบจอง

        participant.leave(clock.instant());
    }

   
    /** ล็อกใบจอง แล้วเช็คว่าคนเรียกเป็นเจ้าของ: คนนอก = 404, ผู้ร่วม = 403 */
    /**
     * เอาไว้ล็อกใบจอง แล้วเช็คว่าคนที่เรียกใช้นั้นเป็นเจ้าของการจองนั้นไหม
     * @param userId id ผู้ใช้
     * @param bookingId id ของการจอง
     * @return ส่งกลับแบบ Booking
     */
    private Booking loadOwnedBookingForUpdate(Long userId, Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(BookingService::bookingNotFound);

        if (booking.getUserId().equals(userId)) {
            return booking;
        }
        boolean isParticipant = participantRepository
                .findById(new BookingParticipantId(bookingId, userId))
                .filter(BookingParticipant::isActive)
                .isPresent();
        if (isParticipant) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "เฉพาะเจ้าของการจองเท่านั้นที่ทำรายการนี้ได้");
        }
        throw bookingNotFound();
    }

   

    /**
     * เอาไว้จ่ายเงินค่าจอง: กดซ้ำตอน CONFIRMED จะไม่เรียก wallet
     * โดยการมีการเช็คเงื่อนไขต่่างๆ และ method นี้เป็นแบบ Transactional
     * @param userId id ของ user ที่ต้องการจ่ายเงิน
     * @param bookingId id ของ booking ที่ต้องการจ่ายเงิน
     */
    @Transactional(noRollbackFor = ApiException.class)   // ให้ EXPIRED ที่ตั้งตอนหมดเวลา commit จริง
    public void pay(Long userId, Long bookingId) {
        Instant now = clock.instant();

        Booking booking = loadOwnedBookingForUpdate(userId, bookingId);   // 404 / 403

        if (booking.getStatus() == BookingStatus.CONFIRMED) {
            return;                                                        // จ่ายแล้ว คืนของเดิม
        }
        if (booking.getStatus() != BookingStatus.PENDING_PAYMENT) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "สถานะการจองไม่ถูกต้อง");
        }
        if (!booking.getHoldUntil().isAfter(now)) {                        // holdUntil <= now
            booking.expire();
            throw new ApiException(HttpStatus.CONFLICT, "HOLD_EXPIRED", "หมดเวลาถือที่นั่งแล้ว");
        }

        if (booking.getPrice().signum() > 0) {                             // ราคา 0 ไม่ต้องเรียก wallet
            walletClient.debit(userId, booking.getPrice(), bookingId, describe(booking));
        }                                                                  // 422 / 503 โยนจากข้างใน

        booking.confirm(now);                                              // CONFIRMED, paidAt, holdUntil=null
    }

   /**
     * เอาไว้ต่อเวลา hold ได้ครั้งเดียว โดยจะมีการเช็คเงื่อนไขต่างๆ และ method นี้เป็นแบบ Transactional
     * @param userId id ของ user ที่ต้องการต่อเวลา hold
     * @param bookingId id ของ booking ที่ต้องการต่อเวลา hold
     */
    @Transactional(noRollbackFor = ApiException.class)
    public void extendHold(Long userId, Long bookingId) {
        Instant now = clock.instant();

        Booking booking = loadOwnedBookingForUpdate(userId, bookingId);    // 404 / 403

        if (booking.getStatus() != BookingStatus.PENDING_PAYMENT) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "สถานะการจองไม่ถูกต้อง");
        }
        if (!booking.getHoldUntil().isAfter(now)) {
            booking.expire();
            throw new ApiException(HttpStatus.CONFLICT, "HOLD_EXPIRED", "หมดเวลาถือที่นั่งแล้ว");
        }
        if (booking.isHoldExtended()) {                                    
            throw new ApiException(HttpStatus.CONFLICT, "HOLD_ALREADY_EXTENDED", "ต่อเวลาไปแล้ว");
        }

        booking.extendHold(settingMinutes());                            
    }

    /**
     * เอาไว้ preview การยกเลิกการจอง โดยจะมีการเช็คเงื่อนไขต่างๆ และ method นี้เป็นแบบ Transactional
     * @param userId id ของ user ที่ต้องการ preview การยกเลิกการจอง
     * @param bookingId id ของ booking ที่ต้องการ preview การยกเลิกการจอง
     */
    @Transactional(readOnly = true)
    public CancelPreviewResponse previewCancel(Long userId, Long bookingId) {
        Instant now = clock.instant();
        Booking booking = loadOwnedBooking(userId, bookingId);
        requireCancellable(booking, now);
        return quote(booking, now);
    }


    /**
     * เอาไว้ยกเลิกการจอง โดยจะมีการเช็คเงื่อนไขต่างๆ และ method นี้เป็นแบบ Transactional
     * @param userId id ของ user ที่ต้องการยกเลิกการจอง
     * @param bookingId id ของ booking ที่ต้องการยกเลิกการจอง
     */
    @Transactional
    public void cancel(Long userId , Long bookingId){
        Instant now = clock.instant();
        Booking booking = loadOwnedBookingForUpdate(userId, bookingId);
        requireCancellable(booking, now);
        CancelPreviewResponse  quote = quote(booking, now);  // คำนวณค่าคืนเงินและเปอร์เซ็นต์คืนเงิน
        if(quote.refundAmount().signum() > 0){
            walletClient.credit(userId, quote.refundAmount(), bookingId, describe(booking));    
        }
        booking.cancel(now, quote.refundAmount());
    }

                
    // ---------- helper ----------


    /** หาแถวผู้ร่วมที่ "ยังอยู่" (leftAt เป็น null) ถ้าไม่มีแถวหรือออกไปแล้วจะได้ Optional ว่าง */
    /**
     * เอาไว้หาแถวผู้ร่วมที่ "ยังอยู่" (leftAt เป็น null) ถ้าไม่มีแถวหรือออกไปแล้วจะได้ Optional ว่าง
     * @param bookingId id การจอง
     * @param userId id ของผู้ร่วม
     * @return ส่งกลับเป็น Optional ของ BookingParticipant ถ้าไม่มีแถวหรือออกไปแล้วจะได้ Optional ว่าง
     */
    private Optional<BookingParticipant> findActiveParticipant(Long bookingId, Long userId) {
        return participantRepository.findById(new BookingParticipantId(bookingId, userId))
                .filter(BookingParticipant::isActive);
    }



    /**
     * เอาไว้เช็คว่าการจองนั้นยังไม่เริ่ม ถ้าเริ่มแล้วจะโยน ApiException
     * @param booking การจองที่ต้องการเช็ค
     * @param now เวลาปัจจุบัน
     */
    private static void requireNotStarted(Booking booking, Instant now) {
        if (!now.isBefore(booking.getStartAt())) {
            throw new ApiException(HttpStatus.CONFLICT, "BOOKING_STARTED", "การจองเริ่มแล้ว ไม่สามารถเชิญผู้ร่วมใช้ได้");
        }
    }



     /**
     * เอาไว้เช็คว่าการจองนั้นเป็นประเภทห้องหรือไม่ ถ้าไม่ใช่จะโยน ApiException
     * @param booking การจองที่ต้องการเช็ค
     */
     private static void requireRoom(Booking booking) {
        if (!ROOM_TYPES.contains(booking.getServiceType())) {
            throw new ApiException(HttpStatus.CONFLICT, "PARTICIPANTS_NOT_ALLOWED", "การจองประเภทนี้เชิญผู้ร่วมใช้ไม่ได้");
        }
    }

    /**
     * เอาไว้เช็คว่าการจองนั้นจ่ายเงินแล้วและยัง active อยู่ ถ้าไม่ใช่จะโยน ApiException
     * @param booking การจองที่ต้องการเช็ค
    */
    private static void requirePaidAndActive(Booking booking) {
        BookingStatus status = booking.getStatus();
        if (status == BookingStatus.PENDING_PAYMENT) {
            throw new ApiException(HttpStatus.CONFLICT, "BOOKING_NOT_PAID", "กรุณาชำระเงินให้เสร็จก่อนเชิญผู้ร่วมใช้");
        }
        // CHECKED_IN ปล่อยผ่านตรงนี้ เพราะจะไปติด BOOKING_STARTED ในขั้นถัดไปอยู่แล้ว
        if (status != BookingStatus.CONFIRMED && status != BookingStatus.CHECKED_IN) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "การจองนี้ไม่สามารถเชิญผู้ร่วมใช้ได้");
        }
    }


    /**
     * เอาไว้คำนวณค่าคืนเงินและเปอร์เซ็นต์คืนเงิน โดยจะมีการเช็คเงื่อนไขต่างๆ 
     * @param booking การจองที่ต้องการคำนวณ
     * @param now เวลาปัจจุบัน
     * @return ส่งกลับเป็น CancelPreviewResponse ที่มีข้อมูลของค่าคืนเงินและเปอร์เซ็นต์คืนเงิน
     */
    private CancelPreviewResponse quote(Booking booking, Instant now) {
        BookingSetting setting = bookingSettingRepository.findById(BookingSetting.SINGLETON_ID).orElseThrow();
        Duration beforeStart = Duration.between(now, booking.getStartAt());
    
        int pct = RefundPolicy.percentFor(beforeStart,setting.getCancelFullRefundHours(), setting.getCancelHalfRefundHours());
        BigDecimal amount = RefundPolicy.refundAmount(booking.getPrice(), pct);
        BigDecimal hours = BigDecimal.valueOf(beforeStart.toSeconds())
                .divide(BigDecimal.valueOf(3600), 2, RoundingMode.DOWN);
    
        return new CancelPreviewResponse(hours, pct, amount);
    }

    

    /**
     * เอาไว้ดึง Booking ที่มี bookingId และ userId ที่ส่งมา โดยจะเช็คว่า userId เป็นเจ้าของ หรือเป็นผู้ร่วมที่ยังไม่ออกจาก booking นี้หรือไม่
     * @param userId id ของ user ที่ต้องการเช็ค
     * @param bookingId id ของ booking ที่ต้องการเช็ค
     * @return ส่งกลับเป็น Booking ที่มีข้อมูลของ booking นั้น
     */
    private Booking loadOwnedBooking(Long userId, Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(BookingService::bookingNotFound);

        if (booking.getUserId().equals(userId)) {
            return booking;
        }
        boolean isParticipant = participantRepository
                .findById(new BookingParticipantId(bookingId, userId))
                .filter(BookingParticipant::isActive)
                .isPresent();
        if (isParticipant) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "เฉพาะเจ้าของการจองเท่านั้นที่ทำรายการนี้ได้");
        }
        throw bookingNotFound();
    }


    /**
     * เอาไว้เช็คว่าการจองนั้นสามารถยกเลิกได้หรือไม่ ถ้าไม่สามารถยกเลิกได้จะโยน ApiException
     * @param booking การจองที่ต้องการเช็ค
     */
    private void requireCancellable(Booking booking, Instant now) {
          if (booking.getStatus() != BookingStatus.CONFIRMED) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_CANCELLABLE", "สถานะการจองไม่ถูกต้อง");
        }
         if (!now.isBefore(booking.getStartAt())) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_CANCELLABLE", "การจองเริ่มแล้ว ไม่สามารถยกเลิกได้");
        }
    }

    /**
     * เอาไว้สร้างข้อความบรรยายการจองสำหรับส่งไป wallet
     * @param booking การจองที่ต้องการบรรยาย
     * @return String ของข้อความบรรยาย
     */
    private String describe(Booking booking) {
    DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm").withZone(ThaiDateRange.TH);
    return booking.getResource().getCode() + " "
            + time.format(booking.getStartAt()) + "-" + time.format(booking.getEndAt());
    }
    /**
     * เอาไว้ดึง setting ของ holdExtendMinutes จาก booking_setting
     * @return int ของ holdExtendMinutes
     */
    private int settingMinutes() {
        BookingSetting setting = bookingSettingRepository.findById(BookingSetting.SINGLETON_ID).orElseThrow();
        return setting.getHoldExtendMinutes();
    }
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
