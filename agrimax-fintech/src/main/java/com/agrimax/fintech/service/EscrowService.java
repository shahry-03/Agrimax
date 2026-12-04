package com.agrimax.fintech.service;

import com.agrimax.common.event.EscrowStatusChangedEvent;
import com.agrimax.common.exception.BadRequestException;
import com.agrimax.common.exception.ResourceNotFoundException;
import com.agrimax.fintech.entity.Escrow;
import com.agrimax.fintech.repository.EscrowRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class EscrowService {

    private static final SecureRandom OTP_RANDOM = new SecureRandom();
    private static final Duration DEFAULT_DISPATCH_SLA = Duration.ofHours(72);

    private final EscrowRepository escrowRepository;
    private final WalletService walletService;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public Escrow holdFunds(UUID dealId, UUID buyerId, UUID sellerId, BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Escrow amount must be greater than 0");
        }
        return escrowRepository.findByDealIdForUpdate(dealId).orElseGet(() -> {
            walletService.debit(
                    buyerId,
                    amount,
                    "Escrow hold for deal " + dealId,
                    dealId,
                    "DEAL",
                    "ESCROW_HOLD:" + dealId
            );

            Escrow escrow = Escrow.builder()
                    .dealId(dealId)
                    .buyerId(buyerId)
                    .sellerId(sellerId)
                    .amount(amount)
                    .status("HELD")
                    .expiresAt(Instant.now().plus(DEFAULT_DISPATCH_SLA))
                    .build();
            log.info("Escrow held: deal={} buyer={} amount={}", dealId, buyerId, amount);
            return escrowRepository.save(escrow);
        });
    }

    /**
     * Farmer or DELIVERY user marks produce dispatched and generates a 6-digit delivery OTP.
     * Return the plaintext OTP once to the caller so it can be shared with the buyer.
     */
    @Transactional
    public String markDispatchedAndGenerateOtp(UUID dealId, UUID actorId) {
        Escrow escrow = escrowRepository.findByDealIdForUpdate(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Escrow not found for deal: " + dealId));

        if (!"HELD".equals(escrow.getStatus())) {
            throw new BadRequestException("Escrow must be HELD to dispatch; current=" + escrow.getStatus());
        }

        String rawOtp = String.format("%06d", OTP_RANDOM.nextInt(1_000_000));
        escrow.setDeliveryOtpHash(sha256(rawOtp));
        escrow.setStatus("DELIVERY_PENDING");
        escrowRepository.save(escrow);

        log.info("Escrow dispatch OTP generated: deal={} actor={}", dealId, actorId);
        return rawOtp;
    }

    /**
     * Buyer confirms delivery by presenting the 6-digit OTP, releasing funds to the seller.
     */
    @Transactional
    public Escrow verifyDeliveryAndRelease(UUID dealId, String rawOtp) {
        Escrow escrow = escrowRepository.findByDealIdForUpdate(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Escrow not found for deal: " + dealId));

        if (!"DELIVERY_PENDING".equals(escrow.getStatus())) {
            throw new BadRequestException("Escrow is " + escrow.getStatus() + ", expected DELIVERY_PENDING");
        }
        if (rawOtp == null || !MessageDigest.isEqual(
                sha256(rawOtp).getBytes(StandardCharsets.UTF_8),
                String.valueOf(escrow.getDeliveryOtpHash()).getBytes(StandardCharsets.UTF_8))) {
            throw new BadRequestException("Invalid delivery OTP");
        }

        return completeRelease(escrow);
    }

    /**
     * Backward-compatible release entrypoint (for direct deal completion when OTP is bypassed).
     */
    @Transactional
    public Escrow releaseFunds(UUID dealId) {
        Escrow escrow = escrowRepository.findByDealIdForUpdate(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Escrow not found for deal: " + dealId));

        if (!"HELD".equals(escrow.getStatus()) && !"DELIVERY_PENDING".equals(escrow.getStatus())) {
            throw new BadRequestException("Escrow is " + escrow.getStatus() + ", cannot release");
        }
        return completeRelease(escrow);
    }

    @Transactional
    public Escrow openDispute(UUID dealId, UUID actorId, String reason) {
        Escrow escrow = escrowRepository.findByDealIdForUpdate(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Escrow not found for deal: " + dealId));

        if (!"HELD".equals(escrow.getStatus()) && !"DELIVERY_PENDING".equals(escrow.getStatus())) {
            throw new BadRequestException("Cannot dispute escrow in state: " + escrow.getStatus());
        }
        escrow.setStatus("DISPUTED");
        escrow.setDisputedBy(actorId);
        escrow.setDisputeReason(reason);
        escrow.setExpiresAt(null); // Freeze auto-refund while admin arbitrates
        return escrowRepository.save(escrow);
    }

    @Transactional
    public Escrow arbitrateDispute(UUID dealId, boolean releaseToSeller) {
        Escrow escrow = escrowRepository.findByDealIdForUpdate(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Escrow not found for deal: " + dealId));

        if (!"DISPUTED".equals(escrow.getStatus())) {
            throw new BadRequestException("Escrow is not DISPUTED");
        }
        return releaseToSeller ? completeRelease(escrow) : completeRefund(escrow);
    }

    @Transactional
    public Escrow refund(UUID dealId) {
        Escrow escrow = escrowRepository.findByDealIdForUpdate(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Escrow not found for deal: " + dealId));

        if (!"HELD".equals(escrow.getStatus()) && !"DELIVERY_PENDING".equals(escrow.getStatus())) {
            throw new BadRequestException("Escrow is " + escrow.getStatus() + ", cannot refund");
        }
        return completeRefund(escrow);
    }

    @Scheduled(fixedDelay = 300_000)
    @Transactional
    public void refundExpiredEscrows() {
        List<Escrow> expired = escrowRepository.findByStatusAndExpiresAtBefore("HELD", Instant.now());
        for (Escrow escrow : expired) {
            log.warn("Auto-refunding expired escrow: deal={}", escrow.getDealId());
            completeRefund(escrow);
        }
    }

    @Transactional(readOnly = true)
    public Escrow getEscrowForDeal(UUID dealId) {
        return escrowRepository.findByDealId(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Escrow not found for deal: " + dealId));
    }

    private Escrow completeRelease(Escrow escrow) {
        walletService.credit(
                escrow.getSellerId(),
                escrow.getAmount(),
                "Escrow release for deal " + escrow.getDealId(),
                escrow.getDealId(),
                "DEAL",
                "ESCROW_RELEASE:" + escrow.getDealId()
        );
        escrow.setStatus("RELEASED");
        escrow.setReleasedAt(Instant.now());
        Escrow saved = escrowRepository.save(escrow);
        eventPublisher.publishEvent(new EscrowStatusChangedEvent(
                saved.getDealId(),
                "RELEASED",
                saved.getBuyerId(),
                saved.getSellerId(),
                saved.getAmount(),
                saved.getReleasedAt()
        ));
        return saved;
    }

    private Escrow completeRefund(Escrow escrow) {
        walletService.credit(
                escrow.getBuyerId(),
                escrow.getAmount(),
                "Escrow refund for deal " + escrow.getDealId(),
                escrow.getDealId(),
                "DEAL",
                "ESCROW_REFUND:" + escrow.getDealId()
        );
        escrow.setStatus("REFUNDED");
        escrow.setReleasedAt(Instant.now());
        Escrow saved = escrowRepository.save(escrow);
        eventPublisher.publishEvent(new EscrowStatusChangedEvent(
                saved.getDealId(),
                "REFUNDED",
                saved.getBuyerId(),
                saved.getSellerId(),
                saved.getAmount(),
                saved.getReleasedAt()
        ));
        return saved;
    }

    private static String sha256(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}