package com.agrimax.fintech.controller;

import com.agrimax.common.dto.ApiResponse;
import com.agrimax.fintech.entity.Escrow;
import com.agrimax.fintech.service.EscrowService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/escrow")
@RequiredArgsConstructor
public class EscrowController {

    private final EscrowService escrowService;

    @PostMapping("/{dealId}/dispatch")
    @PreAuthorize("hasAnyRole('FARMER', 'DELIVERY')")
    public ResponseEntity<ApiResponse<Object>> markDispatched(
            @PathVariable UUID dealId,
            @AuthenticationPrincipal(expression = "id") UUID userId) {
        String otp = escrowService.markDispatchedAndGenerateOtp(dealId, userId);
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("dealId", dealId.toString(), "deliveryOtp", otp),
                "Dispatch recorded; share OTP with buyer on delivery",
                "ترسیل ریکارڈ ہو گئی؛ ڈلیوری پر خریدار کو او ٹی پی دیں"));
    }

    @PostMapping("/{dealId}/verify-delivery")
    @PreAuthorize("hasRole('BUYER')")
    public ResponseEntity<ApiResponse<Escrow>> verifyDelivery(
            @PathVariable UUID dealId,
            @RequestBody Map<String, String> body) {
        Escrow released = escrowService.verifyDeliveryAndRelease(dealId, body.get("otp"));
        return ResponseEntity.ok(ApiResponse.success(
                released,
                "Delivery verified and escrow released",
                "ڈلیوری کی تصدیق ہو گئی اور رقم جاری کر دی گئی"));
    }

    @PostMapping("/{dealId}/dispute")
    @PreAuthorize("hasAnyRole('BUYER', 'FARMER')")
    public ResponseEntity<ApiResponse<Escrow>> openDispute(
            @PathVariable UUID dealId,
            @AuthenticationPrincipal(expression = "id") UUID userId,
            @RequestBody Map<String, String> body) {
        Escrow disputed = escrowService.openDispute(
                dealId, userId, body.getOrDefault("reason", "Quality or delivery mismatch"));
        return ResponseEntity.ok(ApiResponse.success(
                disputed,
                "Escrow frozen for admin arbitration",
                "ایڈمن فیصلے تک رقم محفوظ کر دی گئی ہے"));
    }

    @PostMapping("/{dealId}/arbitrate")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<Escrow>> arbitrate(
            @PathVariable UUID dealId,
            @RequestParam boolean releaseToSeller) {
        Escrow resolved = escrowService.arbitrateDispute(dealId, releaseToSeller);
        return ResponseEntity.ok(ApiResponse.success(
                resolved,
                "Dispute resolved",
                "تنازع حل ہو گیا"));
    }
}