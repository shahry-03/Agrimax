package com.agrimax.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Domain event published when an Escrow transitions to RELEASED, REFUNDED, or DISPUTED.
 */
public record EscrowStatusChangedEvent(
        UUID dealId,
        String status,
        UUID buyerId,
        UUID sellerId,
        BigDecimal amount,
        Instant changedAt
) {}
