package com.agrimax.marketplace.service;

import com.agrimax.common.exception.BadRequestException;
import com.agrimax.fintech.entity.Wallet;
import com.agrimax.fintech.service.EscrowService;
import com.agrimax.fintech.service.WalletService;
import com.agrimax.marketplace.entity.Bid;
import com.agrimax.marketplace.entity.Deal;
import com.agrimax.marketplace.entity.SellPost;
import com.agrimax.marketplace.repository.BidRepository;
import com.agrimax.marketplace.repository.DealRepository;
import com.agrimax.marketplace.repository.SellPostRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BidServiceTest {

    @Mock private BidRepository bidRepository;
    @Mock private SellPostRepository sellPostRepository;
    @Mock private DealRepository dealRepository;
    @Mock private EscrowService escrowService;
    @Mock private WalletService walletService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private BidService bidService;

    private UUID postId;
    private UUID bidId;
    private UUID sellerId;
    private UUID buyerId;
    private SellPost activePost;
    private Bid pendingBid;

    @BeforeEach
    void setUp() {
        bidService = new BidService(
                bidRepository,
                sellPostRepository,
                dealRepository,
                escrowService,
                walletService,
                eventPublisher
        );

        postId = UUID.randomUUID();
        bidId = UUID.randomUUID();
        sellerId = UUID.randomUUID();
        buyerId = UUID.randomUUID();

        activePost = SellPost.builder()
                .id(postId)
                .sellerId(sellerId)
                .status("ACTIVE")
                .quantity(new BigDecimal("10"))
                .askingPrice(new BigDecimal("50"))
                .build();

        pendingBid = Bid.builder()
                .id(bidId)
                .post(activePost)
                .buyerId(buyerId)
                .bidPrice(new BigDecimal("50"))
                .status("PENDING")
                .build();
    }

    @Test
    void placeBidRejectsInsufficientBuyerBalance() {
        when(sellPostRepository.findById(postId)).thenReturn(Optional.of(activePost));
        when(walletService.getOrCreateWallet(buyerId))
                .thenReturn(Wallet.builder().userId(buyerId).balance(BigDecimal.ZERO).build());

        BadRequestException ex = assertThrows(
                BadRequestException.class,
                () -> bidService.placeBid(postId, buyerId, new BigDecimal("50"), "I want to buy it")
        );

        assertTrue(ex.getMessage().contains("Insufficient wallet balance"));
        verify(bidRepository, never()).save(any());
    }

    @Test
    void acceptBidRejectsInsufficientBuyerBalanceWithClearMessage() {
        when(bidRepository.findById(bidId)).thenReturn(Optional.of(pendingBid));
        when(sellPostRepository.findByIdForUpdate(postId)).thenReturn(Optional.of(activePost));
        when(walletService.getOrCreateWallet(buyerId))
                .thenReturn(Wallet.builder().userId(buyerId).balance(BigDecimal.ZERO).build());

        BadRequestException ex = assertThrows(
                BadRequestException.class,
                () -> bidService.acceptBid(bidId, sellerId)
        );

        assertTrue(ex.getMessage().contains("buyer has insufficient wallet balance"));
        verify(dealRepository, never()).save(any());
        verify(escrowService, never()).holdFunds(any(), any(), any(), any());
    }

    @Test
    void acceptBidCreatesDealHoldsEscrowAndMarksPostSold() {
        when(bidRepository.findById(bidId)).thenReturn(Optional.of(pendingBid));
        when(sellPostRepository.findByIdForUpdate(postId)).thenReturn(Optional.of(activePost));
        when(walletService.getOrCreateWallet(buyerId))
                .thenReturn(Wallet.builder().userId(buyerId).balance(new BigDecimal("500")).build());
        when(walletService.getOrCreateWallet(sellerId))
                .thenReturn(Wallet.builder().userId(sellerId).balance(BigDecimal.ZERO).build());
        when(dealRepository.save(any(Deal.class))).thenAnswer(inv -> {
            Deal d = inv.getArgument(0);
            d.setId(UUID.randomUUID());
            return d;
        });
        when(bidRepository.findByPost_IdOrderByBidPriceDesc(postId)).thenReturn(List.of(pendingBid));

        Deal deal = bidService.acceptBid(bidId, sellerId);

        assertNotNull(deal.getId());
        assertEquals("SOLD", activePost.getStatus());
        assertEquals("ACCEPTED", pendingBid.getStatus());
        verify(escrowService).holdFunds(deal.getId(), buyerId, sellerId, new BigDecimal("50"));
        verify(eventPublisher).publishEvent(any(Object.class));
    }
}
