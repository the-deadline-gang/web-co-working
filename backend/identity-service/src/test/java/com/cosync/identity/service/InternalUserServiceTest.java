package com.cosync.identity.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import com.cosync.identity.common.ApiException;
import com.cosync.identity.dto.internal.UserSummary;
import com.cosync.identity.entity.User;
import com.cosync.identity.repository.UserRepository;
import com.cosync.identity.testsupport.TestData;

/**
 * by-email: ใช้ตอนเชิญผู้ร่วม → ถูกระงับ = ไม่พบ (ไม่บอกเหตุผล กันข้อมูลรั่ว)
 * byIds: ใช้แสดงชื่อในรายการ → ถูกระงับยังเห็น · ไม่เกิน 100 id
 */
@ExtendWith(MockitoExtension.class)
class InternalUserServiceTest {

    @Mock UserRepository userRepository;

    InternalUserService service;

    @BeforeEach
    void setUp() {
        service = new InternalUserService(userRepository);
    }

    private static User user(long id, String email) {
        return TestData.user(id, email, "hash");
    }

    // ---------------------------------------------------------------- by-email

    @Test
    @DisplayName("TC-IUS-01 by-email พบ → UserSummary · displayId = U-000045")
    void byEmail_found() {
        when(userRepository.findByEmail("mint@mail.com")).thenReturn(Optional.of(user(45, "mint@mail.com")));

        UserSummary r = service.byEmail("mint@mail.com");

        assertThat(r.userId()).isEqualTo(45L);
        assertThat(r.displayId()).isEqualTo("U-000045");
        assertThat(r.firstName()).isEqualTo("ทดสอบ");
        assertThat(r.lastName()).isEqualTo("ระบบ");
    }

    @Test
    @DisplayName("TC-IUS-02 by-email ตัดเว้นวรรค + ตัวเล็ก ให้ตรงกับตอนสมัคร (' Mint@Mail.COM ' → mint@mail.com)")
    void byEmail_normalizes() {
        when(userRepository.findByEmail("mint@mail.com")).thenReturn(Optional.of(user(45, "mint@mail.com")));

        assertThat(service.byEmail("  Mint@Mail.COM ").userId()).isEqualTo(45L);
    }

    @Test
    @DisplayName("TC-IUS-03 by-email ไม่พบ → 404 USER_NOT_FOUND")
    void byEmail_notFound() {
        when(userRepository.findByEmail("nobody@mail.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.byEmail("nobody@mail.com"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.getCode()).isEqualTo("USER_NOT_FOUND");
                });
    }

    @Test
    @DisplayName("TC-IUS-04 by-email ผู้ใช้ถูกระงับ → 404 ข้อความเดียวกับไม่พบ (ไม่บอกว่าถูกระงับ)")
    void byEmail_suspended() {
        User suspended = user(78, "por@mail.com");
        TestData.suspend(suspended);
        when(userRepository.findByEmail("por@mail.com")).thenReturn(Optional.of(suspended));
        when(userRepository.findByEmail("nobody@mail.com")).thenReturn(Optional.empty());

        ApiException a = catchApi(() -> service.byEmail("por@mail.com"));
        ApiException b = catchApi(() -> service.byEmail("nobody@mail.com"));

        assertThat(a.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(a.getCode()).isEqualTo(b.getCode());
        assertThat(a.getMessage()).isEqualTo(b.getMessage());
    }

    private static ApiException catchApi(Runnable call) {
        try {
            call.run();
        } catch (ApiException e) {
            return e;
        }
        throw new AssertionError("ต้อง throw ApiException");
    }

    // ---------------------------------------------------------------- byIds

    @Test
    @DisplayName("TC-IUS-05 byIds → คืนเฉพาะที่พบ (ส่ง 12, 45, 999 ได้ 2 คน)")
    void byIds_onlyFound() {
        when(userRepository.findByIdIn(List.of(12L, 45L, 999L)))
                .thenReturn(List.of(user(12, "nut@mail.com"), user(45, "mint@mail.com")));

        List<UserSummary> r = service.byIds(List.of(12L, 45L, 999L));

        assertThat(r).extracting(UserSummary::userId).containsExactly(12L, 45L);
    }

    @Test
    @DisplayName("TC-IUS-06 byIds ผู้ใช้ถูกระงับยังได้ชื่อ (การจองเก่าต้องแสดงชื่อได้)")
    void byIds_includesSuspended() {
        User suspended = user(78, "por@mail.com");
        TestData.suspend(suspended);
        when(userRepository.findByIdIn(List.of(78L))).thenReturn(List.of(suspended));

        assertThat(service.byIds(List.of(78L))).extracting(UserSummary::userId).containsExactly(78L);
    }

    @Test
    @DisplayName("TC-IUS-07 byIds list ว่าง → list ว่าง ไม่ query DB")
    void byIds_empty() {
        assertThat(service.byIds(List.of())).isEmpty();
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("TC-IUS-08 byIds 100 ตัวพอดีได้ · 101 ตัว → 400 VALIDATION_FAILED ไม่ query")
    void byIds_limit() {
        List<Long> hundred = LongStream.rangeClosed(1, 100).boxed().toList();
        when(userRepository.findByIdIn(hundred)).thenReturn(List.of());
        assertThat(service.byIds(hundred)).isEmpty();

        List<Long> tooMany = LongStream.rangeClosed(1, 101).boxed().toList();
        assertThatThrownBy(() -> service.byIds(tooMany))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getCode()).isEqualTo("VALIDATION_FAILED");
                });
        verify(userRepository, never()).findByIdIn(tooMany);
    }
}
