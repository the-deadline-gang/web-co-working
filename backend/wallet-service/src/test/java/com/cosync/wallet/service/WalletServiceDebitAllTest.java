package com.cosync.wallet.service;

import static com.cosync.wallet.testsupport.ApiErrors.assertApiError;
import static com.cosync.wallet.testsupport.WalletTestData.savedDebit;
import static com.cosync.wallet.testsupport.WalletTestData.wallet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.cosync.wallet.common.ApiException;
import com.cosync.wallet.dto.transaction.TransactionResponse;
import com.cosync.wallet.dto.wallet.MoneyMoveBatchRequest;
import com.cosync.wallet.dto.wallet.MoneyMoveRequest;
import com.cosync.wallet.entity.RefType;
import com.cosync.wallet.entity.TransactionType;
import com.cosync.wallet.entity.Wallet;
import com.cosync.wallet.entity.WalletTransaction;
import com.cosync.wallet.repository.WalletRepository;
import com.cosync.wallet.repository.WalletSettingRepository;
import com.cosync.wallet.repository.WalletTransactionRepository;

/**
 * B-04b: debitAll ตัดหลายรายการ (ค่ายืม + เงินมัดจำ) ในทรานแซกชันเดียว
 * แต่ละแถวใน ledger ได้ key เป็น "{key}#0", "{key}#1", ... เพราะคอลัมน์ key ห้ามซ้ำ
 * ตัวละคร: user 4 มี wallet id 1 · ยืมอุปกรณ์ loan 5 · key จาก booking = "loan-5-out"
 */
@ExtendWith(MockitoExtension.class)
class WalletServiceDebitAllTest {

    private static final Long USER = 4L;
    private static final String KEY = "loan-5-out";

    @Mock WalletRepository walletRepository;
    @Mock WalletTransactionRepository walletTransactionRepository;
    @Mock WalletSettingRepository walletSettingRepository;

    @InjectMocks WalletService walletService;

    // ---------------------------------------------------------------- helpers

    private static MoneyMoveRequest fee(String amount) {
        return new MoneyMoveRequest(new BigDecimal(amount), TransactionType.LOAN_FEE, RefType.LOAN, 5L, "ค่ายืม");
    }

    private static MoneyMoveRequest deposit(String amount) {
        return new MoneyMoveRequest(new BigDecimal(amount), TransactionType.DEPOSIT_HOLD, RefType.LOAN, 5L, "มัดจำ");
    }

    private static MoneyMoveBatchRequest batch(MoneyMoveRequest... items) {
        return new MoneyMoveBatchRequest(List.of(items));
    }

    private void walletExists(Wallet w) {
        when(walletRepository.findByUserIdForUpdate(USER)).thenReturn(Optional.of(w));
    }

    /** save() ของจริงให้ id มา (10, 11, ...) ตรงนี้จำลองให้เหมือน DB */
    private void saveAssignsIds() {
        AtomicLong next = new AtomicLong(10);
        when(walletTransactionRepository.save(any(WalletTransaction.class))).thenAnswer(inv -> {
            WalletTransaction t = inv.getArgument(0);
            ReflectionTestUtils.setField(t, "id", next.getAndIncrement());
            return t;
        });
    }

    /** แถว ledger ที่เคยบันทึกไว้แล้วจากคำขอครั้งก่อน */
    private WalletTransaction previousRow(long txnId, MoneyMoveRequest item, int index) {
        return savedDebit(txnId, item.amount().toPlainString(), KEY + "#" + index, item.requestHash(USER, "debit"));
    }

    private void previousRowExists(WalletTransaction row, int index) {
        when(walletTransactionRepository.findByIdempotencyKey(KEY + "#" + index)).thenReturn(Optional.of(row));
    }

    private void noPreviousRow(int index) {
        when(walletTransactionRepository.findByIdempotencyKey(KEY + "#" + index)).thenReturn(Optional.empty());
    }

    // ================================================================ ตัดสำเร็จ

    @Test
    @DisplayName("TC-DBA-01 ตัด 2 รายการ (20 + 300) → ยอดลดตามผลรวม · 2 แถว · key #0 #1 · balanceAfter ต่อกัน 480 → 180")
    void ok() {
        Wallet w = wallet(1L, USER, "500.00");
        MoneyMoveRequest f = fee("20");
        MoneyMoveRequest d = deposit("300");
        walletExists(w);
        noPreviousRow(0);
        saveAssignsIds();

        List<TransactionResponse> r = walletService.debitAll(USER, KEY, batch(f, d));

        assertEquals(2, r.size());
        assertEquals(10L, r.get(0).txnId());
        assertEquals(TransactionType.LOAN_FEE, r.get(0).type());
        assertEquals(new BigDecimal("-20.00"), r.get(0).amount());
        assertEquals(new BigDecimal("480.00"), r.get(0).balanceAfter());
        assertEquals(11L, r.get(1).txnId());
        assertEquals(TransactionType.DEPOSIT_HOLD, r.get(1).type());
        assertEquals(new BigDecimal("-300.00"), r.get(1).amount());
        assertEquals(new BigDecimal("180.00"), r.get(1).balanceAfter());
        assertEquals(new BigDecimal("180.00"), w.getBalance());

        ArgumentCaptor<WalletTransaction> saved = ArgumentCaptor.forClass(WalletTransaction.class);
        verify(walletTransactionRepository, times(2)).save(saved.capture());
        assertEquals(KEY + "#0", saved.getAllValues().get(0).getIdempotencyKey());
        assertEquals(KEY + "#1", saved.getAllValues().get(1).getIdempotencyKey());
        assertEquals(f.requestHash(USER, "debit"), saved.getAllValues().get(0).getRequestHash());
        assertEquals(d.requestHash(USER, "debit"), saved.getAllValues().get(1).getRequestHash());
    }

    @Test
    @DisplayName("TC-DBA-02 ล็อก wallet ก่อนเช็ก key ก่อนบันทึก (กันคำขอซ้ำที่มาพร้อมกัน)")
    void locksFirst() {
        walletExists(wallet(1L, USER, "500.00"));
        noPreviousRow(0);
        saveAssignsIds();

        walletService.debitAll(USER, KEY, batch(fee("20"), deposit("300")));

        InOrder order = inOrder(walletRepository, walletTransactionRepository);
        order.verify(walletRepository).findByUserIdForUpdate(USER);
        order.verify(walletTransactionRepository).findByIdempotencyKey(KEY + "#0");
        order.verify(walletTransactionRepository, times(2)).save(any());
    }

    @Test
    @DisplayName("TC-DBA-03 ยอดพอดีผลรวมเป๊ะ (320 ตัด 320) → ผ่าน ยอดเหลือ 0.00")
    void exactBalance() {
        Wallet w = wallet(1L, USER, "320.00");
        walletExists(w);
        noPreviousRow(0);
        saveAssignsIds();

        walletService.debitAll(USER, KEY, batch(fee("20"), deposit("300")));

        assertEquals(new BigDecimal("0.00"), w.getBalance());
    }

    @Test
    @DisplayName("TC-DBA-04 ส่งรายการเดียว → ใช้ key #0 เหมือนกัน")
    void singleItem() {
        Wallet w = wallet(1L, USER, "500.00");
        walletExists(w);
        noPreviousRow(0);
        saveAssignsIds();

        List<TransactionResponse> r = walletService.debitAll(USER, KEY, batch(fee("20")));

        assertEquals(1, r.size());
        ArgumentCaptor<WalletTransaction> saved = ArgumentCaptor.forClass(WalletTransaction.class);
        verify(walletTransactionRepository).save(saved.capture());
        assertEquals(KEY + "#0", saved.getValue().getIdempotencyKey());
    }

    @Test
    @DisplayName("TC-DBA-05 key ยาว 98 พอดี → ผ่าน (ต่อ #0 แล้วยาว 100 พอดีคอลัมน์)")
    void keyAtLimit() {
        String longKey = "k".repeat(98);
        walletExists(wallet(1L, USER, "500.00"));
        when(walletTransactionRepository.findByIdempotencyKey(longKey + "#0")).thenReturn(Optional.empty());
        saveAssignsIds();

        walletService.debitAll(USER, longKey, batch(fee("20")));

        ArgumentCaptor<WalletTransaction> saved = ArgumentCaptor.forClass(WalletTransaction.class);
        verify(walletTransactionRepository).save(saved.capture());
        assertEquals(100, saved.getValue().getIdempotencyKey().length());
    }

    // ================================================================ ยอดไม่พอ

    @Test
    @DisplayName("TC-DBA-06 ยอด 100 ตัด 20 + 300 → 422 ไม่ตัดอะไรเลย · shortfall = 220 (จากยอดรวม ไม่ใช่ทีละรายการ)")
    void insufficient() {
        Wallet w = wallet(1L, USER, "100.00");
        walletExists(w);
        noPreviousRow(0);

        ApiException e = assertApiError(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_BALANCE",
                () -> walletService.debitAll(USER, KEY, batch(fee("20"), deposit("300"))));

        assertEquals("100.00", e.getDetails().get("balance"));
        assertEquals("220.00", e.getDetails().get("shortfall"));
        assertEquals(new BigDecimal("100.00"), w.getBalance());          // ค่ายืม 20 ที่ตัดได้ ก็ไม่ถูกตัด
        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-DBA-07 แต่ละรายการตัดได้ทีละอัน แต่รวมกันไม่พอ (250: 200 + 100) → 422 ขาด 50 · ไม่ตัดรายการแรก")
    void eachAffordableButTotalNot() {
        Wallet w = wallet(1L, USER, "250.00");
        walletExists(w);
        noPreviousRow(0);

        ApiException e = assertApiError(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_BALANCE",
                () -> walletService.debitAll(USER, KEY, batch(fee("200"), deposit("100"))));

        assertEquals("50.00", e.getDetails().get("shortfall"));
        assertEquals(new BigDecimal("250.00"), w.getBalance());
        verify(walletTransactionRepository, never()).save(any());
    }

    // ================================================================ รูปแบบคำขอผิด

    @Test
    @DisplayName("TC-DBA-08 key ว่าง → 400 ไม่แตะ DB")
    void blankKey() {
        assertApiError(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                () -> walletService.debitAll(USER, " ", batch(fee("20"))));

        verifyNoInteractions(walletRepository, walletTransactionRepository);
    }

    @Test
    @DisplayName("TC-DBA-09 key ยาว 99 → 400 (ต่อ #0 แล้วเกิน 100 ตัวอักษรของคอลัมน์)")
    void keyTooLong() {
        assertApiError(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                () -> walletService.debitAll(USER, "k".repeat(99), batch(fee("20"))));

        verifyNoInteractions(walletRepository, walletTransactionRepository);
    }

    @Test
    @DisplayName("TC-DBA-10 มีรายการเงินเข้า (REFUND) ในชุด → 400 · ไม่ล็อก wallet ไม่บันทึก")
    void creditTypeInBatch() {
        MoneyMoveRequest refund = new MoneyMoveRequest(new BigDecimal("50"), TransactionType.REFUND,
                RefType.LOAN, 5L, null);

        assertApiError(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                () -> walletService.debitAll(USER, KEY, batch(fee("20"), refund)));

        verifyNoInteractions(walletRepository, walletTransactionRepository);
    }

    @Test
    @DisplayName("TC-DBA-11 type = TOPUP ในชุด → 400 (เติมเงินต้องมาจาก webhook เท่านั้น)")
    void topupTypeInBatch() {
        MoneyMoveRequest topup = new MoneyMoveRequest(new BigDecimal("500"), TransactionType.TOPUP,
                RefType.LOAN, 5L, null);

        assertApiError(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                () -> walletService.debitAll(USER, KEY, batch(topup)));

        verifyNoInteractions(walletRepository, walletTransactionRepository);
    }

    @Test
    @DisplayName("TC-DBA-12 refType = TOPUP → 400")
    void topupRefType() {
        MoneyMoveRequest bad = new MoneyMoveRequest(new BigDecimal("20"), TransactionType.LOAN_FEE,
                RefType.TOPUP, 5L, null);

        assertApiError(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                () -> walletService.debitAll(USER, KEY, batch(bad)));

        verifyNoInteractions(walletRepository, walletTransactionRepository);
    }

    @Test
    @DisplayName("TC-DBA-13 รายการที่ 2 ผิด (รายการแรกถูก) → 400 ทั้งชุด · ตรวจก่อนล็อก จึงไม่ตัดรายการแรก")
    void secondItemInvalid() {
        MoneyMoveRequest refund = new MoneyMoveRequest(new BigDecimal("50"), TransactionType.REFUND,
                RefType.LOAN, 5L, null);

        assertApiError(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                () -> walletService.debitAll(USER, KEY, batch(fee("20"), refund)));

        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-DBA-14 ไม่มี wallet → 404 WALLET_NOT_FOUND · ไม่บันทึก")
    void walletNotFound() {
        when(walletRepository.findByUserIdForUpdate(USER)).thenReturn(Optional.empty());

        assertApiError(HttpStatus.NOT_FOUND, "WALLET_NOT_FOUND",
                () -> walletService.debitAll(USER, KEY, batch(fee("20"))));

        verify(walletTransactionRepository, never()).save(any());
    }

    // ================================================================ ส่งซ้ำ (Idempotency)

    @Test
    @DisplayName("TC-DBA-15 ส่งซ้ำ key เดิม body เดิม → ได้ 2 รายการเดิม ไม่ตัดซ้ำ · ยอดน้อยแล้วก็ยังได้ผลเดิม ไม่ใช่ 422")
    void replaySameRequest() {
        Wallet w = wallet(1L, USER, "0.00");
        MoneyMoveRequest f = fee("20");
        MoneyMoveRequest d = deposit("300");
        walletExists(w);
        previousRowExists(previousRow(10L, f, 0), 0);
        previousRowExists(previousRow(11L, d, 1), 1);
        noPreviousRow(2);

        List<TransactionResponse> r = walletService.debitAll(USER, KEY, batch(f, d));

        assertEquals(List.of(10L, 11L), r.stream().map(TransactionResponse::txnId).toList());
        assertEquals(new BigDecimal("0.00"), w.getBalance());
        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-DBA-16 key เดิม แต่จำนวนเงินต่าง → 409 IDEMPOTENCY_CONFLICT · ไม่ตัดเงิน")
    void replayDifferentAmount() {
        Wallet w = wallet(1L, USER, "1000.00");
        previousRowExists(previousRow(10L, fee("20"), 0), 0);
        walletExists(w);

        assertApiError(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                () -> walletService.debitAll(USER, KEY, batch(fee("99"), deposit("300"))));

        assertEquals(new BigDecimal("1000.00"), w.getBalance());
        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-DBA-17 ครั้งก่อนส่ง 2 รายการ ครั้งนี้ส่งแค่รายการแรกที่ตรงกัน → 409 (ไม่ใช่คำขอเดียวกัน)")
    void replayFewerItems() {
        MoneyMoveRequest f = fee("20");
        walletExists(wallet(1L, USER, "500.00"));
        previousRowExists(previousRow(10L, f, 0), 0);
        previousRowExists(previousRow(11L, deposit("300"), 1), 1);      // แถว #1 ของครั้งก่อนยังอยู่

        assertApiError(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                () -> walletService.debitAll(USER, KEY, batch(f)));

        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-DBA-18 ครั้งก่อนส่ง 1 รายการ ครั้งนี้ส่ง 2 → 409 (แถว #1 ไม่เคยมี)")
    void replayMoreItems() {
        MoneyMoveRequest f = fee("20");
        walletExists(wallet(1L, USER, "500.00"));
        previousRowExists(previousRow(10L, f, 0), 0);
        noPreviousRow(1);

        assertApiError(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                () -> walletService.debitAll(USER, KEY, batch(f, deposit("300"))));

        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-DBA-19 ส่งซ้ำแต่สลับลำดับรายการ → 409 (ตำแหน่ง #0 hash ไม่ตรง)")
    void replaySwappedOrder() {
        MoneyMoveRequest f = fee("20");
        MoneyMoveRequest d = deposit("300");
        walletExists(wallet(1L, USER, "500.00"));
        previousRowExists(previousRow(10L, f, 0), 0);

        assertApiError(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                () -> walletService.debitAll(USER, KEY, batch(d, f)));

        verify(walletTransactionRepository, never()).save(any());
    }
}
