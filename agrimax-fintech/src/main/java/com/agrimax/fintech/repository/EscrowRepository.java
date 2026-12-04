package com.agrimax.fintech.repository;

import com.agrimax.fintech.entity.Escrow;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface EscrowRepository extends JpaRepository<Escrow, UUID> {

    Optional<Escrow> findByDealId(UUID dealId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Escrow e WHERE e.dealId = :dealId")
    Optional<Escrow> findByDealIdForUpdate(@Param("dealId") UUID dealId);

    List<Escrow> findByStatusAndExpiresAtBefore(String status, Instant now);

    long countByStatus(String status);

    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM Escrow e WHERE e.status = :status")
    BigDecimal sumAmountByStatus(@Param("status") String status);
}