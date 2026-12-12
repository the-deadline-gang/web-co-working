package com.cosync.wallet.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.cosync.wallet.common.ApiException;
import com.cosync.wallet.dto.transaction.TransactionResponse;
import com.cosync.wallet.dto.wallet.WalletResponse;
import com.cosync.wallet.entity.RefType;
import com.cosync.wallet.entity.TransactionType;
import com.cosync.wallet.service.WalletService;

@WebMvcTest(InternalWalletController.class)
@TestPropertySource(properties = "app.internal.token=test-internal-token")
class InternalWalletControllerTest {

    private static final String TOKEN = "test-internal-token";
    private static final String DEBIT_BODY = """
            {"amount": 240, "type": "BOOKING", "refType": "BOOKING", "refId": 192, "note": "B-ROOM-02"}
            """;

    private static final String FEE_ITEM =
            "{\"amount\": 20, \"type\": \"LOAN_FEE\", \"refType\": \"LOAN\", \"refId\": 5, \"note\": \"ค่ายืม\"}";
    private static final String DEPOSIT_ITEM =
            "{\"amount\": 300, \"type\": \"DEPOSIT_HOLD\", \"refType\": \"LOAN\", \"refId\": 5, \"note\": \"มัดจำ\"}";
    private static final String BATCH_BODY = "{\"items\": [" + FEE_ITEM + ", " + DEPOSIT_ITEM + "]}";

    @Autowired MockMvc mockMvc;

    @MockitoBean WalletService walletService;

    @Test
    @DisplayName("TC-INT-H01 สร้าง wallet ด้วย token ถูก → 200")
    void create_ok() throws Exception {
        when(walletService.createIfAbsent(12L)).thenReturn(new WalletResponse(7L, "W-000007", new BigDecimal("0.00")));

        mockMvc.perform(post("/internal/wallets").header("X-Internal-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\": 12}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayId").value("W-000007"));
    }

    @Test
    @DisplayName("TC-INT-H02 ไม่มี / ผิด token → 401 ไม่ถึง service")
    void create_noToken() throws Exception {
        mockMvc.perform(post("/internal/wallets")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\": 12}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_TOKEN"));
        mockMvc.perform(post("/internal/wallets").header("X-Internal-Token", "wrong")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\": 12}"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H03 ไม่ส่ง userId → 400")
    void create_missingUserId() throws Exception {
        mockMvc.perform(post("/internal/wallets").header("X-Internal-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H04 debit สำเร็จ → 200 พร้อมยอดหลังตัด")
    void debit_ok() throws Exception {
        when(walletService.debit(eq(4L), eq("booking-192-pay"), any())).thenReturn(new TransactionResponse(
                10L, TransactionType.BOOKING, new BigDecimal("-240.00"), new BigDecimal("60.00"),
                RefType.BOOKING, 192L, "B-ROOM-02", Instant.parse("2026-11-14T05:00:00Z")));

        mockMvc.perform(post("/internal/wallets/4/debit").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "booking-192-pay")
                        .contentType(MediaType.APPLICATION_JSON).content(DEBIT_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txnId").value(10))
                .andExpect(jsonPath("$.balanceAfter").value(60.0));
    }

    @Test
    @DisplayName("TC-INT-H05 ไม่ส่ง Idempotency-Key → 400")
    void debit_missingKey() throws Exception {
        mockMvc.perform(post("/internal/wallets/4/debit").header("X-Internal-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content(DEBIT_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details['Idempotency-Key']").exists());
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H06 amount ติดลบ → 400 ที่ field amount")
    void debit_negativeAmount() throws Exception {
        mockMvc.perform(post("/internal/wallets/4/debit").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": -1, \"type\": \"BOOKING\", \"refType\": \"BOOKING\", \"refId\": 192}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.amount").exists());
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H07 ยอดไม่พอ → 422 พร้อม details")
    void debit_insufficient() throws Exception {
        when(walletService.debit(eq(4L), eq("k"), any())).thenThrow(new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                "INSUFFICIENT_BALANCE", "ยอด Wallet ไม่พอ", Map.of("balance", "60.00", "shortfall", "180.00")));

        mockMvc.perform(post("/internal/wallets/4/debit").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(DEBIT_BODY))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"))
                .andExpect(jsonPath("$.details.shortfall").value("180.00"));
    }

    @Test
    @DisplayName("TC-INT-H08 credit ส่งต่อไป service")
    void credit_ok() throws Exception {
        when(walletService.credit(eq(4L), eq("refund-1"), any())).thenReturn(new TransactionResponse(
                11L, TransactionType.REFUND, new BigDecimal("120.00"), new BigDecimal("180.00"),
                RefType.BOOKING, 192L, null, Instant.parse("2026-11-14T05:00:00Z")));

        mockMvc.perform(post("/internal/wallets/4/credit").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "refund-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 120, \"type\": \"REFUND\", \"refType\": \"BOOKING\", \"refId\": 192}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("REFUND"));
    }

    // ---------------------------------------------------------------- B-04b: GET ยอด + debits

    private static TransactionResponse loanTxn(long id, TransactionType type, String amount, String balanceAfter) {
        return new TransactionResponse(id, type, new BigDecimal(amount), new BigDecimal(balanceAfter),
                RefType.LOAN, 5L, null, Instant.parse("2026-11-14T05:00:00Z"));
    }

    @Test
    @DisplayName("TC-INT-H09 GET ยอดคงเหลือ → 200 · userId มาจาก path")
    void getWallet_ok() throws Exception {
        when(walletService.getByUserId(4L)).thenReturn(new WalletResponse(1L, "W-000001", new BigDecimal("360.00")));

        mockMvc.perform(get("/internal/wallets/4").header("X-Internal-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.walletId").value(1))
                .andExpect(jsonPath("$.displayId").value("W-000001"))
                .andExpect(jsonPath("$.balance").value(360.0));
    }

    @Test
    @DisplayName("TC-INT-H10 GET ยอด ไม่มี wallet → 404 · ไม่มี token → 401")
    void getWallet_notFoundAndNoToken() throws Exception {
        when(walletService.getByUserId(99L))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "WALLET_NOT_FOUND", "ไม่พบกระเป๋าเงิน"));

        mockMvc.perform(get("/internal/wallets/99").header("X-Internal-Token", TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WALLET_NOT_FOUND"));
        mockMvc.perform(get("/internal/wallets/4")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("TC-INT-H11 debits สำเร็จ → 200 เป็น array 2 รายการเรียงตามที่ส่ง · ส่ง userId, key, body ต่อให้ service ถูก")
    void debits_ok() throws Exception {
        when(walletService.debitAll(eq(4L), eq("loan-5-out"), any())).thenReturn(List.of(
                loanTxn(10L, TransactionType.LOAN_FEE, "-20.00", "480.00"),
                loanTxn(11L, TransactionType.DEPOSIT_HOLD, "-300.00", "180.00")));

        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "loan-5-out")
                        .contentType(MediaType.APPLICATION_JSON).content(BATCH_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].txnId").value(10))
                .andExpect(jsonPath("$[0].type").value("LOAN_FEE"))
                .andExpect(jsonPath("$[1].txnId").value(11))
                .andExpect(jsonPath("$[1].balanceAfter").value(180.0));
        verify(walletService).debitAll(eq(4L), eq("loan-5-out"), any());
    }

    @Test
    @DisplayName("TC-INT-H12 debits ไม่มี / ผิด token → 401 ไม่ถึง service")
    void debits_noToken() throws Exception {
        mockMvc.perform(post("/internal/wallets/4/debits").header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(BATCH_BODY))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", "wrong")
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(BATCH_BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H13 debits ไม่ส่ง Idempotency-Key → 400")
    void debits_missingKey() throws Exception {
        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content(BATCH_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details['Idempotency-Key']").exists());
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H14 debits items ว่าง / ไม่ส่ง items → 400 VALIDATION_FAILED")
    void debits_emptyItems() throws Exception {
        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"items\": []}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H15 debits 11 รายการ → 400 (เกินสูงสุด 10) · 10 รายการผ่าน")
    void debits_tooManyItems() throws Exception {
        String eleven = "{\"items\": [" + String.join(",", Collections.nCopies(11, FEE_ITEM)) + "]}";
        String ten = "{\"items\": [" + String.join(",", Collections.nCopies(10, FEE_ITEM)) + "]}";
        when(walletService.debitAll(eq(4L), eq("k"), any())).thenReturn(List.of());

        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(eleven))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(ten))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC-INT-H16 debits รายการในชุดผิด (amount ติดลบ) / เป็น null → 400 ไม่ถึง service")
    void debits_badItem() throws Exception {
        String negative = "{\"items\": [{\"amount\": -1, \"type\": \"LOAN_FEE\", \"refType\": \"LOAN\", \"refId\": 5}]}";

        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(negative))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"items\": [null]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("TC-INT-H17 debits ยอดรวมไม่พอ → 422 พร้อม balance / shortfall")
    void debits_insufficient() throws Exception {
        when(walletService.debitAll(eq(4L), eq("k"), any())).thenThrow(new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                "INSUFFICIENT_BALANCE", "ยอด Wallet ไม่พอ", Map.of("balance", "100.00", "shortfall", "220.00")));

        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(BATCH_BODY))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"))
                .andExpect(jsonPath("$.details.balance").value("100.00"))
                .andExpect(jsonPath("$.details.shortfall").value("220.00"));
    }

    @Test
    @DisplayName("TC-INT-H18 debits key ซ้ำกับคำขออื่น → 409 IDEMPOTENCY_CONFLICT ส่งต่อ")
    void debits_conflict() throws Exception {
        when(walletService.debitAll(eq(4L), eq("k"), any())).thenThrow(new ApiException(HttpStatus.CONFLICT,
                "IDEMPOTENCY_CONFLICT", "Idempotency-Key นี้ถูกใช้กับคำขออื่นแล้ว"));

        mockMvc.perform(post("/internal/wallets/4/debits").header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", "k")
                        .contentType(MediaType.APPLICATION_JSON).content(BATCH_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
    }
}
