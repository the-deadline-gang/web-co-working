package com.cosync.booking.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cosync.booking.entity.Booking;
import com.cosync.booking.entity.BookingParticipant;
import com.cosync.booking.entity.BookingParticipantId;

public interface BookingParticipantRepository  extends  JpaRepository<BookingParticipant, BookingParticipantId>{
    List<BookingParticipant> findByBooking(Booking booking);  //เอาไว้หาหลายคน
    List<BookingParticipant> findByBookingIn(Collection<Booking> bookings); 
    long countByBookingAndLeftAtIsNull(Booking booking); //เอาไว้หาคนเดียว
}
