package com.agrimax;

import com.agrimax.ai.service.DialogSlotManager;
import com.agrimax.ai.websocket.VoiceSession;
import com.agrimax.common.exception.BadRequestException;
import com.agrimax.fintech.entity.Escrow;
import com.agrimax.fintech.service.EscrowService;
import com.agrimax.fintech.service.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class EscrowAndVoiceVerificationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void dbProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("agrimax.payments.webhook-secret", () -> "test-secret");
    }

    @Autowired WalletService walletService;
    @Autowired EscrowService escrowService;
    @Autowired DialogSlotManager dialogSlotManager;
    @Autowired MockMvc mockMvc;

    // Layer 1: Concurrency & Double-Spend Prevention
    @Test
    void concurrentDebitsNeverOverdrawWallet() throws Exception {
        UUID buyerId = UUID.randomUUID();
        walletService.createWallet(buyerId);
        walletService.credit(buyerId, new BigDecimal("1000.00"), "Seed", null, "TEST");

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    walletService.debit(buyerId, new BigDecimal("600.00"), "Race", null, "TEST");
                    successes.incrementAndGet();
                } catch (BadRequestException ignored) {}
                return null;
            });
        }

        ready.await();
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));

        assertEquals(1, successes.get(), "Exactly one 600 PKR debit should succeed");
        assertEquals(0, new BigDecimal("400.00").compareTo(walletService.getWallet(buyerId).getBalance()));
    }

    // Layer 2: 6-State Escrow & OTP Release Invariants
    @Test
    void escrowRequiresValidDeliveryOtpAndBlocksDoubleRelease() {
        UUID buyer = UUID.randomUUID();
        UUID seller = UUID.randomUUID();
        UUID dealId = UUID.randomUUID();
        walletService.createWallet(buyer);
        walletService.createWallet(seller);
        walletService.credit(buyer, new BigDecimal("5000.00"), "Seed", null, "TEST");

        escrowService.holdFunds(dealId, buyer, seller, new BigDecimal("2500.00"));
        String otp = escrowService.markDispatchedAndGenerateOtp(dealId, seller);

        assertThrows(BadRequestException.class, () -> escrowService.verifyDeliveryAndRelease(dealId, "000000"));
        Escrow released = escrowService.verifyDeliveryAndRelease(dealId, otp);
        assertEquals("RELEASED", released.getStatus());
        assertThrows(BadRequestException.class, () -> escrowService.refund(dealId));
    }

    // Layer 3: Webhook HMAC Verification & Idempotency
    @Test
    void paymentWebhookRejectsBadSignatureAndDeduplicatesRetries() throws Exception {
        UUID userId = UUID.randomUUID();
        walletService.createWallet(userId);
        String body = String.format(
                "{\"provider\":\"JAZZCASH\",\"txnRef\":\"JC-999\",\"userId\":\"%s\",\"amount\":1500.00,\"status\":\"SUCCESS\"}",
                userId);

        mockMvc.perform(post("/api/v1/payments/webhooks/jazzcash")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "deadbeef")
                        .content(body))
                .andExpect(status().isUnauthorized());

        String sig = hmac("test-secret", body);
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/v1/payments/webhooks/jazzcash")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("X-Signature", sig)
                            .content(body))
                    .andExpect(status().isOk());
        }

        assertEquals(0, new BigDecimal("1500.00").compareTo(walletService.getWallet(userId).getBalance()));
    }

    // Layer 4: Multi-Turn Voice Slot-Filling & Voice PIN Gate
    @Test
    void voiceDialogFillsSlotsAcrossTurnsAndVerifiesPin() throws Exception {
        VoiceSession session = new VoiceSession("s1", "sess1", UUID.randomUUID(), "ur", null);
        assertEquals("quantity", dialogSlotManager.mergeAndFindMissingSlot(
                session, "CREATE_SELL_POST", Map.of("crop", "Wheat")).orElseThrow());
        assertEquals("askingPrice", dialogSlotManager.mergeAndFindMissingSlot(
                session, "CREATE_SELL_POST", Map.of("quantity", 500)).orElseThrow());
        assertTrue(dialogSlotManager.mergeAndFindMissingSlot(
                session, "CREATE_SELL_POST", Map.of("askingPrice", 4200)).isEmpty());

        String pinHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest("4821".getBytes(StandardCharsets.UTF_8)));
        assertTrue(dialogSlotManager.verifySpokenConfirmation("Mera pin 4821 hai", pinHash));
        assertFalse(dialogSlotManager.verifySpokenConfirmation("Mera pin 1111 hai", pinHash));
    }

    private static String hmac(String secret, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}