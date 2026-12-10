package com.cosync.booking.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.enumtype.ServiceType;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;


public interface ResourceRepository extends JpaRepository<Resource, Long> {
    List<Resource> findByServiceTypeAndActiveTrue(ServiceType serviceType);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints({
        // รอคิวล็อกสูงสุด 3 วินาที (3000 ms) ถ้าเกินจะโยน LockTimeoutException
        @QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000") 
    })
    @Query("SELECT r FROM Resource r WHERE r.id = :id")
    Optional<Resource> findByIdForUpdate(@Param("id") Long id);
}
