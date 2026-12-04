package com.agrimax.fintech.controller;

import com.agrimax.common.dto.ApiResponse;
import com.agrimax.fintech.entity.Transaction;
import com.agrimax.fintech.service.WalletService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/payments/webhooks")
@RequiredArgsConstructor
public class PaymentGatewayController {

    private final WalletService walletService;
    private final ObjectMapper objectMapper;

    @Value("${agrimax.payments.webhook-secret:change-me-in-prod}")
    private String webhookSecret;

    public record GatewayWebhookPayload(
            String provider, // JAZZCASH | EASYPAISA | RAAST
            String txnRef,
            UUID userId,
            BigDecimal amount,
            String status
    ) {}

    @PostMapping("/{provider}")
    public ResponseEntity<ApiResponse<Object>> handleWebhook(
            @PathVariable String provider,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody String rawBody) throws Exception {

        if (!verifyHmac(rawBody, signature)) {
            log.warn("Rejected forged {} webhook signature", provider);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResponse.error("INVALID_SIGNATURE", "Invalid webhook signature", "غلط ویب ہک دستخط"));
        }

        GatewayWebhookPayload payload = objectMapper.readValue(rawBody, GatewayWebhookPayload.class);

        if (!"SUCCESS".equalsIgnoreCase(payload.status())) {
            return ResponseEntity.ok(ApiResponse.success(
                    Map.of("status", payload.status()),
                    "Ignored non-success status",
                    "غیر کامیاب ادائیگی نظر انداز کر دی گئی"));
        }

        String idempotencyKey = "GW:" + provider.toUpperCase() + ":" + payload.txnRef();
        Transaction tx = walletService.credit(
                payload.userId(),
                payload.amount(),
                provider.toUpperCase() + " wallet top-up (" + payload.txnRef() + ")",
                null,
                "GATEWAY_TOPUP",
                idempotencyKey
        );

        return ResponseEntity.ok(ApiResponse.success(
                Map.of("transactionId", tx.getId().toString(), "idempotencyKey", idempotencyKey),
                "Wallet credited",
                "والیٹ میں رقم شامل کر دی گئی"));
    }

    private boolean verifyHmac(String rawBody, String providedHex) {
        if (providedHex == null || providedHex.isBlank()) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    providedHex.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }
}