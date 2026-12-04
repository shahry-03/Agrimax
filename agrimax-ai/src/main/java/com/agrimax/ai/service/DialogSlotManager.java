package com.agrimax.ai.service;

import com.agrimax.ai.websocket.VoiceSession;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
public class DialogSlotManager {

    private static final Set<String> FINANCIAL_INTENTS = Set.of(
            "ACCEPT_BID", "RELEASE_ESCROW", "COMPLETE_DEAL", "WITHDRAW_FUNDS"
    );

    private static final Map<String, List<String>> REQUIRED_SLOTS = Map.of(
            "CREATE_SELL_POST", List.of("crop", "quantity", "askingPrice")
    );

    public boolean isFinancialIntent(String intent) {
        return intent != null && FINANCIAL_INTENTS.contains(intent.toUpperCase(Locale.ROOT));
    }

    /**
     * Merges newly extracted slots into the active session and returns the first missing slot, if any.
     */
    public Optional<String> mergeAndFindMissingSlot(VoiceSession session, String intent, Map<String, Object> newSlots) {
        if (intent != null && !intent.equals(session.getPendingIntent())) {
            session.clearPendingDialog();
            session.setPendingIntent(intent);
        }
        if (newSlots != null) {
            newSlots.forEach((k, v) -> {
                if (v != null && !String.valueOf(v).isBlank()) {
                    session.getPendingSlots().put(k, v);
                }
            });
        }

        List<String> required = REQUIRED_SLOTS.getOrDefault(session.getPendingIntent(), List.of());
        for (String slot : required) {
            if (!session.getPendingSlots().containsKey(slot)) {
                return Optional.of(slot);
            }
        }
        return Optional.empty();
    }

    public String buildSlotPrompt(String missingSlot, String lang) {
        boolean urdu = lang == null || lang.startsWith("ur");
        return switch (missingSlot) {
            case "crop" -> urdu
                    ? "آپ کون سی فصل بیچنا چاہتے ہیں؟"
                    : "Which crop would you like to sell?";
            case "quantity" -> urdu
                    ? "کتنی مقدار بیچنی ہے؟ کلوگرام یا من میں بتائیں۔"
                    : "How much quantity would you like to list, in kg or maund?";
            case "askingPrice" -> urdu
                    ? "فی یونٹ کتنی قیمت رکھنا چاہتے ہیں؟"
                    : "What asking price per unit would you like to set?";
            default -> urdu
                    ? "براہِ کرم مزید تفصیل بتائیں۔"
                    : "Please provide the remaining detail.";
        };
    }

    public String buildFinancialConfirmPrompt(String intent, Map<String, Object> slots, String lang) {
        boolean urdu = lang == null || lang.startsWith("ur");
        String amount = String.valueOf(slots.getOrDefault("amount", ""));
        return urdu
                ? "تصدیق کے لیے اپنا چار ہندسوں کا وائس پن بولیں یا 'ہاں تصدیق کریں' کہیں۔ " + amount
                : "Please speak your 4-digit Voice PIN or say 'yes confirm' to execute " + intent + ".";
    }

    public boolean verifySpokenConfirmation(String transcript, String storedVoicePinHash) {
        if (transcript == null || transcript.isBlank()) return false;
        String normalized = transcript.trim().toLowerCase(Locale.ROOT);

        // Extract 4-digit spoken PIN if present
        String digits = normalized.replaceAll("\\D+", "");
        if (digits.length() == 4 && storedVoicePinHash != null && !storedVoicePinHash.isBlank()) {
            return MessageDigest.isEqual(
                    sha256(digits).getBytes(StandardCharsets.UTF_8),
                    storedVoicePinHash.getBytes(StandardCharsets.UTF_8)
            );
        }
        // Fallback explicit verbal confirmation when no PIN is configured
        return (storedVoicePinHash == null || storedVoicePinHash.isBlank())
                && (normalized.contains("confirm") || normalized.contains("haan") || normalized.contains("ہاں"));
    }

    private static String sha256(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}