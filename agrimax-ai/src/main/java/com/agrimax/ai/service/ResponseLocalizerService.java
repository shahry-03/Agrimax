package com.agrimax.ai.service;

import com.agrimax.ai.llm.HybridLlmService;
import com.agrimax.common.voice.CommandResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Localizes voice command responses into the user's detected spoken language
 * (e.g., English, Urdu, Sindhi, Punjabi, Pashto) while preserving numeric prices and units.
 */
@Slf4j
@Service
public class ResponseLocalizerService {

    private static final int CACHE_MAX_SIZE = 500;

    private final HybridLlmService llm;
    private final LanguageDetector languageDetector;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    @Autowired
    public ResponseLocalizerService(
            @Autowired(required = false) HybridLlmService llm,
            LanguageDetector languageDetector) {
        this.llm = llm;
        this.languageDetector = languageDetector;
    }

    /**
     * Resolve the spoken/displayed text for a CommandResult in {@code targetLang}.
     */
    public String localize(CommandResult result, String targetLang) {
        if (result == null) return "";

        if (result.data() instanceof Map<?, ?> dataMap) {
            Object preLocalized = dataMap.get("messageLocalized");
            if (preLocalized instanceof String s && !s.isBlank()) {
                return s.trim();
            }
        }

        return localizeText(result.messageEn(), result.messageUr(), targetLang);
    }

    /**
     * Localize English/Urdu messages into {@code targetLang}.
     */
    public String localizeText(String messageEn, String messageUr, String targetLang) {
        String normLang = normalizeLang(targetLang);

        if ("en".equals(normLang)) {
            return firstNonBlank(messageEn, messageUr);
        }
        if ("ur".equals(normLang)) {
            return firstNonBlank(messageUr, messageEn);
        }

        String sourceText = firstNonBlank(messageEn, messageUr);
        if (sourceText.isBlank()) return "";

        String cacheKey = normLang + "|" + sourceText;
        String cached = cache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        if (llm != null) {
            try {
                String langName = languageDisplayName(normLang);
                String systemPrompt = """
                        You are a translator for AgriMax, a Pakistani agricultural assistant.
                        Translate the assistant message accurately into natural, spoken %s.
                        Rules:
                        - Preserve all numbers, Rs/PKR currency values, dates, and market/crop names accurately.
                        - Use standard Perso-Arabic script (e.g. سنڌي script for Sindhi).
                        - Output ONLY the translated plain text. No JSON, no quotes, no markdown, no extra explanation.
                        """.formatted(langName);

                String translated = llm.chat(systemPrompt, sourceText, 0.2, 220);
                translated = cleanLlmPlainText(translated);
                if (!translated.isBlank()) {
                    if (cache.size() < CACHE_MAX_SIZE) {
                        cache.put(cacheKey, translated);
                    }
                    return translated;
                }
            } catch (Exception e) {
                log.warn("Response localization to '{}' failed ({}), using fallback", normLang, e.getMessage());
            }
        }

        return fallbackLocalized(messageEn, messageUr, normLang);
    }

    public String normalizeLang(String lang) {
        if (lang == null || lang.isBlank()) return "en";
        String normalized = languageDetector != null ? languageDetector.normalizeWhisperLanguage(lang) : null;
        if (normalized != null) return normalized;
        String lower = lang.trim().toLowerCase(Locale.ROOT);
        return lower.length() > 2 ? lower.substring(0, 2) : lower;
    }

    private String languageDisplayName(String code) {
        return switch (code) {
            case "sd" -> "Sindhi (سنڌي Arabic script)";
            case "pa" -> "Punjabi (Shahmukhi script)";
            case "ps" -> "Pashto (پښتو script)";
            case "ur" -> "Urdu (اردو script)";
            default -> "English";
        };
    }

    private String cleanLlmPlainText(String raw) {
        if (raw == null) return "";
        String cleaned = raw
                .replaceAll("```[a-zA-Z]*\\s*", "")
                .replaceAll("```\\s*", "")
                .trim();
        if ((cleaned.startsWith("\"") && cleaned.endsWith("\""))
                || (cleaned.startsWith("'") && cleaned.endsWith("'"))) {
            if (cleaned.length() >= 2) {
                cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
            }
        }
        return cleaned;
    }

    private String fallbackLocalized(String messageEn, String messageUr, String lang) {
        if ("sd".equals(lang) || "pa".equals(lang) || "ps".equals(lang)) {
            return firstNonBlank(messageUr, messageEn);
        }
        return firstNonBlank(messageEn, messageUr);
    }

    private String firstNonBlank(String primary, String secondary) {
        if (primary != null && !primary.isBlank()) return primary.trim();
        if (secondary != null && !secondary.isBlank()) return secondary.trim();
        return "";
    }
}
