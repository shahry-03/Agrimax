package com.agrimax.marketplace.service;

import com.agrimax.common.event.DealCancelledEvent;
import com.agrimax.common.event.DealCompletedEvent;
import com.agrimax.common.event.EscrowStatusChangedEvent;
import com.agrimax.common.exception.BadRequestException;
import com.agrimax.common.exception.ResourceNotFoundException;
import com.agrimax.common.exception.UnauthorizedException;
import com.agrimax.fintech.entity.Escrow;
import com.agrimax.fintech.service.EscrowService;
import com.agrimax.marketplace.entity.Bid;
import com.agrimax.marketplace.entity.Deal;
import com.agrimax.marketplace.entity.SellPost;
import com.agrimax.marketplace.repository.BidRepository;
import com.agrimax.marketplace.repository.DealRepository;
import com.agrimax.marketplace.repository.SellPostRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class DealService {

    private final DealRepository dealRepository;
    private final SellPostRepository sellPostRepository;
    private final BidRepository bidRepository;
    private final EscrowService escrowService;
    private final ApplicationEventPublisher eventPublisher;

    // ── Queries ──

    @Transactional
    public List<Deal> getDealsForUser(UUID userId) {
        List<Deal> deals = dealRepository.findBySellerIdOrBuyerIdOrderByCreatedAtDesc(userId, userId);
        deals.forEach(this::reconcileAndAttachEscrow);
        return deals;
    }

    @Transactional
    public Deal getDealById(UUID dealId, UUID userId) {
        Deal deal = dealRepository.findById(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Deal not found: " + dealId));
        if (!deal.getSellerId().equals(userId) && !deal.getBuyerId().equals(userId)) {
            throw new ResourceNotFoundException("Deal not found");
        }
        return reconcileAndAttachEscrow(deal);
    }

    @EventListener
    @Transactional
    public void onEscrowStatusChanged(EscrowStatusChangedEvent event) {
        if (event == null || event.dealId() == null) return;
        dealRepository.findById(event.dealId()).ifPresent(deal -> {
            if ("RELEASED".equalsIgnoreCase(event.status()) && "PENDING".equalsIgnoreCase(deal.getStatus())) {
                deal.setStatus("COMPLETED");
                deal.setCompletedAt(event.changedAt() != null ? event.changedAt() : Instant.now());
                dealRepository.save(deal);
                eventPublisher.publishEvent(new DealCompletedEvent(
                        deal.getId(), deal.getSellerId(), deal.getBuyerId(), deal.getFinalPrice()));
                log.info("✅ Deal {} synced to COMPLETED after escrow release", deal.getId());
            } else if ("REFUNDED".equalsIgnoreCase(event.status()) && "PENDING".equalsIgnoreCase(deal.getStatus())) {
                markDealCancelledFromEscrow(deal);
                eventPublisher.publishEvent(new DealCancelledEvent(
                        deal.getId(), deal.getSellerId(), deal.getBuyerId(), deal.getFinalPrice()));
                log.info("↩️ Deal {} synced to CANCELLED after escrow refund", deal.getId());
            }
        });
    }

    private Deal reconcileAndAttachEscrow(Deal deal) {
        try {
            Escrow escrow = escrowService.getEscrowForDeal(deal.getId());
            if (escrow == null) return deal;
            deal.setEscrowStatus(escrow.getStatus());

            if ("PENDING".equalsIgnoreCase(deal.getStatus())) {
                if ("RELEASED".equalsIgnoreCase(escrow.getStatus())) {
                    deal.setStatus("COMPLETED");
                    deal.setCompletedAt(escrow.getReleasedAt() != null ? escrow.getReleasedAt() : Instant.now());
                    dealRepository.save(deal);
                    log.info("🔄 Reconciled deal {} PENDING → COMPLETED (escrow already RELEASED)", deal.getId());
                } else if ("REFUNDED".equalsIgnoreCase(escrow.getStatus())) {
                    markDealCancelledFromEscrow(deal);
                    log.info("🔄 Reconciled deal {} PENDING → CANCELLED (escrow already REFUNDED)", deal.getId());
                }
            }
        } catch (ResourceNotFoundException ignored) {
            // Deal has no escrow row yet
        } catch (Exception e) {
            log.debug("Could not reconcile escrow for deal {}: {}", deal.getId(), e.getMessage());
        }
        return deal;
    }

    private void markDealCancelledFromEscrow(Deal deal) {
        deal.setStatus("CANCELLED");
        dealRepository.save(deal);
        if (deal.getPost() != null && !"ACTIVE".equalsIgnoreCase(deal.getPost().getStatus())) {
            SellPost post = deal.getPost();
            post.setStatus("ACTIVE");
            sellPostRepository.save(post);
        }
        if (deal.getBid() != null && !"REJECTED".equalsIgnoreCase(deal.getBid().getStatus())) {
            Bid bid = deal.getBid();
            bid.setStatus("REJECTED");
            bidRepository.save(bid);
        }
    }

    // ── Complete deal → release escrow to seller ──

    /**
     * Buyer confirms delivery → escrow released to seller.
     * Can be called by buyer OR seller (typically buyer).
     */
    @Transactional
    public Deal completeDeal(UUID dealId, UUID userId) {
        Deal deal = dealRepository.findById(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Deal not found: " + dealId));

        if (!deal.getSellerId().equals(userId) && !deal.getBuyerId().equals(userId)) {
            throw new UnauthorizedException("Not your deal");
        }
        if (!"PENDING".equalsIgnoreCase(deal.getStatus())) {
            throw new BadRequestException("Deal is " + deal.getStatus() + ", cannot complete");
        }

        // Release escrow → seller gets paid
        escrowService.releaseFunds(dealId);

        deal.setStatus("COMPLETED");
        deal.setCompletedAt(Instant.now());
        deal.setEscrowStatus("RELEASED");
        deal = dealRepository.save(deal);

        log.info("✅ Deal completed: {} | seller={} paid {}",
                dealId, deal.getSellerId(), deal.getFinalPrice());

        eventPublisher.publishEvent(new DealCompletedEvent(
                deal.getId(), deal.getSellerId(), deal.getBuyerId(), deal.getFinalPrice()));

        return deal;
    }

    // ── Cancel deal → refund escrow to buyer ──

    @Transactional
    public Deal cancelDeal(UUID dealId, UUID userId) {
        Deal deal = dealRepository.findById(dealId)
                .orElseThrow(() -> new ResourceNotFoundException("Deal not found: " + dealId));

        if (!deal.getSellerId().equals(userId) && !deal.getBuyerId().equals(userId)) {
            throw new UnauthorizedException("Not your deal");
        }
        if (!"PENDING".equalsIgnoreCase(deal.getStatus())) {
            throw new BadRequestException("Deal is " + deal.getStatus() + ", cannot cancel");
        }

        // Refund escrow → buyer gets money back
        escrowService.refund(dealId);

        deal.setStatus("CANCELLED");
        deal.setEscrowStatus("REFUNDED");
        deal = dealRepository.save(deal);

        // Re-list post
        if (deal.getPost() != null) {
            SellPost post = deal.getPost();
            post.setStatus("ACTIVE");
            sellPostRepository.save(post);
        }

        // Reject original bid
        if (deal.getBid() != null) {
            Bid bid = deal.getBid();
            bid.setStatus("REJECTED");
            bidRepository.save(bid);
        }

        log.info("↩️ Deal cancelled: {} | buyer refunded {}",
                dealId, deal.getFinalPrice());

        eventPublisher.publishEvent(new DealCancelledEvent(
                deal.getId(), deal.getSellerId(), deal.getBuyerId(), deal.getFinalPrice()));

        return deal;
    }
}