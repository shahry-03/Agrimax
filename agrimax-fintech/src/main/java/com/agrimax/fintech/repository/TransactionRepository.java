package com.agrimax.fintech.repository;

import com.agrimax.fintech.entity.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TransactionRepository extends JpaRepository<Transaction, UUID> {
    List<Transaction> findByWallet_UserIdOrderByCreatedAtDesc(UUID userId);
    Optional<Transaction> findByIdempotencyKey(String idempotencyKey);
}