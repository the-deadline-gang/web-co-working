package com.cosync.wallet.controller;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cosync.wallet.dto.transaction.TransactionResponse;
import com.cosync.wallet.dto.wallet.CreateWalletRequest;
import com.cosync.wallet.dto.wallet.MoneyMoveBatchRequest;
import com.cosync.wallet.dto.wallet.MoneyMoveRequest;
import com.cosync.wallet.dto.wallet.WalletResponse;
import com.cosync.wallet.service.WalletService;

import jakarta.validation.Valid;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;


/** API ภายในให้ service อื่นเรียก ต้องส่ง X-Internal-Token (ตรวจใน InternalTokenInterceptor) */
@RestController
@RequestMapping("/internal/wallets")
public class InternalWalletController {

    private final WalletService walletService;

    public InternalWalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @PostMapping
    public WalletResponse create(@Valid @RequestBody CreateWalletRequest req) {
        return walletService.createIfAbsent(req.userId());
    }

    @PostMapping("/{userId}/debit")
    public TransactionResponse debit(@PathVariable Long userId,
                                    @RequestHeader("Idempotency-Key") String idempotencyKey,
                                    @Valid @RequestBody MoneyMoveRequest req) {
        return walletService.debit(userId, idempotencyKey, req);
    }

    @PostMapping("/{userId}/credit")
    public TransactionResponse credit(@PathVariable Long userId,
                                    @RequestHeader("Idempotency-Key") String idempotencyKey,
                                    @Valid @RequestBody MoneyMoveRequest req) {
        return walletService.credit(userId, idempotencyKey, req);
    }

    @GetMapping("/{userId}")
    public WalletResponse getUserById(@PathVariable Long userId) {
        return walletService.getByUserId(userId);
    }

    @PostMapping("/{userId}/debits")
    public List<TransactionResponse> debits(@PathVariable Long userId,
                                            @RequestHeader("Idempotency-Key") String idempotencyKey,
                                            @Valid @RequestBody MoneyMoveBatchRequest req) {
        return walletService.debitAll(userId, idempotencyKey, req);
    }
    
}
