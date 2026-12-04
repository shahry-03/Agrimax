package com.agrimax.fintech.service;

import com.agrimax.common.exception.BadRequestException;
import com.agrimax.common.exception.ResourceNotFoundException;
import com.agrimax.fintech.entity.Transaction;
import com.agrimax.fintech.entity.Wallet;
import com.agrimax.fintech.repository.TransactionRepository;
import com.agrimax.fintech.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class WalletService {

    private final WalletRepository walletRepository;
    private final TransactionRepository transactionRepository;

    @Transactional
    public Wallet createWallet(UUID userId) {
        return walletRepository.findByUserId(userId)
                .orElseGet(() -> {
                    log.info("Creating wallet for user: {}", userId);
                    return walletRepository.save(Wallet.builder().userId(userId).build());
                });
    }

    @Transactional(readOnly = true)
    public Wallet getWallet(UUID userId) {
        return walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));
    }

    @Transactional(readOnly = true)
    public List<Transaction> getTransactions(UUID userId) {
        return transactionRepository.findByWallet_UserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional
    public Wallet getOrCreateWallet(UUID userId) {
        return walletRepository.findByUserId(userId)
                .orElseGet(() -> {
                    log.info("Auto-creating wallet for user: {}", userId);
                    return walletRepository.saveAndFlush(Wallet.builder().userId(userId).build());
                });
    }

    @Transactional
    public Transaction credit(UUID userId, BigDecimal amount, String description, UUID refId, String refType) {
        return credit(userId, amount, description, refId, refType, null);
    }

    @Transactional
    public Transaction credit(UUID userId, BigDecimal amount, String description,
                              UUID refId, String refType, String idempotencyKey) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Credit amount must be greater than 0");
        }
        if (idempotencyKey != null) {
            Optional<Transaction> existing = transactionRepository.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                log.info("Idempotent credit replay skipped: key={}", idempotencyKey);
                return existing.get();
            }
        }

        Wallet wallet = lockOrCreateWallet(userId);
        wallet.setBalance(wallet.getBalance().add(amount));
        walletRepository.save(wallet);

        return transactionRepository.save(Transaction.builder()
                .wallet(wallet)
                .type("CREDIT")
                .amount(amount)
                .description(description)
                .referenceId(refId)
                .referenceType(refType)
                .idempotencyKey(idempotencyKey)
                .build());
    }

    @Transactional
    public Transaction debit(UUID userId, BigDecimal amount, String description, UUID refId, String refType) {
        return debit(userId, amount, description, refId, refType, null);
    }

    @Transactional
    public Transaction debit(UUID userId, BigDecimal amount, String description,
                             UUID refId, String refType, String idempotencyKey) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Debit amount must be greater than 0");
        }
        if (idempotencyKey != null) {
            Optional<Transaction> existing = transactionRepository.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                log.info("Idempotent debit replay skipped: key={}", idempotencyKey);
                return existing.get();
            }
        }

        Wallet wallet = lockOrCreateWallet(userId);

        if (wallet.getBalance().compareTo(amount) < 0) {
            throw new BadRequestException(
                    "Insufficient wallet balance (available: Rs " + wallet.getBalance()
                            + ", required: Rs " + amount + "). Please top up wallet first.");
        }

        wallet.setBalance(wallet.getBalance().subtract(amount));
        walletRepository.save(wallet);

        return transactionRepository.save(Transaction.builder()
                .wallet(wallet)
                .type("DEBIT")
                .amount(amount)
                .description(description)
                .referenceId(refId)
                .referenceType(refType)
                .idempotencyKey(idempotencyKey)
                .build());
    }

    private Wallet lockOrCreateWallet(UUID userId) {
        return walletRepository.findByUserIdForUpdate(userId).orElseGet(() -> {
            getOrCreateWallet(userId);
            return walletRepository.findByUserIdForUpdate(userId)
                    .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for user: " + userId));
        });
    }
}