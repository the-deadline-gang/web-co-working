package com.cosync.identity.service;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.cosync.identity.common.ApiException;
import com.cosync.identity.dto.internal.UserSummary;
import com.cosync.identity.entity.UserStatus;
import com.cosync.identity.repository.UserRepository;

@Service 
public class InternalUserService {
    private final UserRepository userRepository;
    public static final int MAX_IDS = 100;

    public InternalUserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }


    /**
     * หาสมาชิกจากอีเมล ใช้ตอน booking เชิญผู้ร่วมใช้ห้อง
     * ผู้ใช้ที่ไม่ได้ ACTIVE (ถูกระงับ) ถือว่าไม่พบ ตอบ 404 แบบเดียวกับไม่มีอีเมลนี้
     * จะได้เชิญไม่ได้ และไม่บอกผู้เชิญว่าบัญชีนั้นถูกระงับ
     * @param email อีเมล (ตัดเว้นวรรคและแปลงเป็นตัวเล็กให้ก่อนค้น)
     * @return UserSummary ของผู้ใช้ที่พบ
     * @throws ApiException 404 USER_NOT_FOUND
     */
    public UserSummary  byEmail(String email){
        return UserSummary.from(userRepository.findByEmail(email.trim().toLowerCase())
        .filter(u -> u.getStatus() == UserStatus.ACTIVE)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "ไม่พบผู้ใช้")));
    }

    /**
     * ข้อมูลสรุปของสมาชิกหลายคนในครั้งเดียว ใช้แสดงชื่อในรายการจองและรายงาน
     * คืนเฉพาะ id ที่พบ (ไม่เรียงตาม ids ที่ส่งมา) · รวมผู้ใช้ที่ถูกระงับด้วย เพราะการจองเก่ายังต้องแสดงชื่อ
     * @param ids user id ไม่เกิน MAX_IDS ตัว
     * @throws ApiException 400 VALIDATION_FAILED ถ้าเกิน MAX_IDS
     */
    public List<UserSummary> byIds(List<Long> ids){
        if (ids.size() > MAX_IDS){
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "ขอได้ครั้งละไม่เกิน " + MAX_IDS + " คน");
        }
        if (ids.isEmpty()){
            return List.of();
        }
        return userRepository.findByIdIn(ids).stream().map(UserSummary::from).toList();
    }
}
