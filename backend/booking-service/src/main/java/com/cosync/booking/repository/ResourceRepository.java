package com.cosync.booking.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cosync.booking.entity.Resource;
import com.cosync.booking.entity.enumtype.ServiceType;


public interface ResourceRepository extends JpaRepository<Resource, Long> {
    
    List<Resource> findByServiceTypeAndActiveTrue(ServiceType serviceType);
}
