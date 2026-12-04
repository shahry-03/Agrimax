package com.agrimax.ai.rag.service;

import com.agrimax.ai.rag.repository.KnowledgeDocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Seeds foundational AgriMax platform documentation and Pakistani farming guides
 * into the GLOBAL RAG knowledge base on first startup.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RagKnowledgeSeeder implements ApplicationRunner {

    private final RagPipelineService ragPipelineService;
    private final KnowledgeDocumentRepository docRepo;

    private record SeedDoc(String title, String sourceType, String content) {}

    private static final List<SeedDoc> SEED_DOCS = List.of(
            new SeedDoc(
                    "AgriMax Platform Overview & Multi-Role System",
                    "PLATFORM_DOC",
                    "AgriMax is an AI-first agricultural trading platform for Pakistan supporting four roles: FARMER, BUYER, ADMIN, and DELIVERY. "
                    + "Farmers authenticate using their Pakistani phone number (03XX) and a 6-digit SMS OTP, and primarily sell crops or check mandi rates via Urdu or English voice commands. "
                    + "Buyers and Admins register and sign in with email and password, supporting email verification, password reset, and optional TOTP two-factor authentication (2FA) with backup codes."
            ),
            new SeedDoc(
                    "AgriMax Marketplace, Bidding & 6-State Hardened Escrow",
                    "PLATFORM_DOC",
                    "Farmers list produce in the Marketplace as SellPosts specifying crop, quantity, unit (kg or maund), asking price, and location. "
                    + "Buyers place competitive bids on active listings. When a farmer accepts a bid, a Deal is created and funds are debited from the buyer's wallet into Escrow (status HELD) with a 72-hour dispatch SLA. "
                    + "The farmer or delivery partner marks the order dispatched, generating a 6-digit Delivery OTP. Upon physical delivery, the buyer enters the 6-digit Delivery OTP to verify delivery and release escrow funds to the farmer's wallet (status RELEASED). "
                    + "If either party opens a dispute, escrow moves to DISPUTED and auto-refund is frozen until an Admin arbitrates to release funds to the seller or refund the buyer."
            ),
            new SeedDoc(
                    "AgriMax Digital Wallet, Payments & Voice PIN Security",
                    "PLATFORM_DOC",
                    "Every verified AgriMax user gets a PKR digital wallet recording CREDIT, DEBIT, ESCROW_HOLD, and ESCROW_RELEASE ledger transactions with idempotency keys and optimistic locking. "
                    + "Buyers can top up via JazzCash, EasyPaisa, or Raast gateway webhooks. Sensitive financial voice actions such as accepting a bid, releasing escrow, or completing a deal require spoken 4-digit Voice PIN confirmation or explicit verbal confirmation."
            ),
            new SeedDoc(
                    "Wheat (Gandum) Cultivation & Fertilizer Guide for Pakistan",
                    "AGRI_GUIDE",
                    "In Pakistan, wheat (gandum) is the primary Rabi crop sown from November to mid-December and harvested from April to May. "
                    + "Recommended fertilizer practice includes applying DAP and potash at sowing time, followed by urea split across first irrigation (crown root initiation, 20-25 days after sowing) and tillering. "
                    + "Watch for yellow/brown rust during humid February-March weather and harvest when grain moisture drops below 12-14% to avoid post-harvest spoilage and fetch top mandi prices."
            ),
            new SeedDoc(
                    "Rice (Chawal / Basmati) Cultivation & Irrigation Guide",
                    "AGRI_GUIDE",
                    "Rice (chawal, especially Super Basmati and Kainat in Punjab) is a Kharif crop transplanted in June-July and harvested in October-November. "
                    + "Maintain 2-3 inches of standing water during vegetative growth and drain fields 10-15 days before harvesting for uniform ripening. "
                    + "Monitor for stem borer, leaf folder, and bacterial leaf blight; avoid excessive nitrogen late in the season."
            ),
            new SeedDoc(
                    "Cotton (Kapas) & Sugarcane (Ganna) Crop Protection",
                    "AGRI_GUIDE",
                    "Cotton (kapas) is sown April-May in Punjab and Sindh. Scout weekly for whitefly, jassid, pink bollworm, and CLCuV; irrigate carefully during boll formation without waterlogging. "
                    + "Sugarcane (ganna) requires deep ploughing, balanced NPK, earthing-up to prevent lodging, and red-rot resistant varieties."
            ),
            new SeedDoc(
                    "Mandi Pricing Strategy & Post-Harvest Storage Tips",
                    "MARKET_GUIDE",
                    "Before listing crops on AgriMax Marketplace, farmers should compare min, max, and average daily mandi rates across Lahore, Multan, Faisalabad, Gujranwala, and Karachi mandis. "
                    + "Clean and grade produce (removing moisture and impurities) to secure higher buyer bids, and store grain in dry, ventilated bags off the floor if holding for post-harvest price recovery."
            ),
            new SeedDoc(
                    "AgriMax Voice Assistant Commands Guide (Urdu & English)",
                    "PLATFORM_DOC",
                    "Users can speak in Urdu, Roman Urdu, or English to AgriMax Voice Assistant: ask for live crop prices ('gehu ki keemat kya hai' / 'wheat price'), create sell posts ('50 kilo chawal 4000 mein bechna hai'), "
                    + "check wallet balance ('mera wallet dikhao'), get tailored crop advice ('kapas ke liye khad ka mashwara'), view notifications or deals, and navigate pages ('market kholo', 'wallet kholo')."
            )
    );

    @Override
    public void run(ApplicationArguments args) {
        if (!ragPipelineService.isEnabled()) {
            return;
        }
        try {
            long existing = docRepo.countByScope("GLOBAL");
            if (existing > 0) {
                log.debug("[RAG-Seed] {} global chunks already present, skipping seed", existing);
                return;
            }
            for (SeedDoc doc : SEED_DOCS) {
                ragPipelineService.ingestDocument(
                        doc.title(),
                        doc.content(),
                        "GLOBAL",
                        doc.sourceType(),
                        null,
                        null,
                        "en",
                        Map.of("seeded", true)
                );
            }
            log.info("[RAG-Seed] Seeded {} global knowledge documents", SEED_DOCS.size());
        } catch (Exception e) {
            log.warn("[RAG-Seed] Skipped global seeding: {}", e.getMessage());
        }
    }
}
