package com.agrimax.ai.service;

import com.agrimax.ai.llm.HybridLlmService;
import com.agrimax.ai.rag.dto.RagContext;
import com.agrimax.ai.rag.service.RagPipelineService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * High-level AI chat service — delegates to HybridLlmService (Gemini + Groq)
 * enriched with persistent Hybrid RAG context and conversation memory.
 */
@Slf4j
@Service
public class GeminiChatService {

    private final HybridLlmService llm;
    private final ObjectMapper objectMapper;
    private final RagPipelineService ragPipelineService;

    private static final String HELP_SYSTEM_PROMPT = """
            You are AgriMax AI, a helpful agricultural assistant for Pakistani farmers and buyers.
            Answer questions using the retrieved Project & Farming Knowledge and Recent Conversation History below whenever relevant, remembering earlier turns and user facts.
            Respond warmly in BOTH Urdu (Roman or Urdu script) and English.

            Format your response as JSON:
            {"urdu": "Urdu response here", "english": "English response here"}

            Keep responses concise (1-3 sentences), accurate, and farmer-appropriate.
            """;

    private static final String TIP_SYSTEM_PROMPT = """
            You are an agricultural advisor for Pakistani farmers.
            Generate a single, practical farming tip for today (%s).
            
            Consider the current season (Pakistan climate) and common crops:
            wheat, rice, corn, cotton, sugarcane, mustard, chickpea, potato, onion, tomato.
            
            Format as JSON only:
            {
              "titleUr": "Urdu Roman title (short, 5-8 words)",
              "titleEn": "English title (short, 5-8 words)",
              "tipUr": "Tip in Urdu Roman (2-3 sentences)",
              "tipEn": "Tip in English (2-3 sentences)",
              "category": "one of: price|planting|harvest|weather|pest|irrigation|market"
            }
            """.formatted(LocalDate.now());

    @Autowired
    public GeminiChatService(
            HybridLlmService llm,
            ObjectMapper objectMapper,
            RagPipelineService ragPipelineService) {
        this.llm = llm;
        this.objectMapper = objectMapper;
        this.ragPipelineService = ragPipelineService;
    }

    public GeminiChatService(HybridLlmService llm, ObjectMapper objectMapper) {
        this(llm, objectMapper, null);
    }

    // ══════════════════════════════════════════════════════════
    // PUBLIC API
    // ══════════════════════════════════════════════════════════

    public String[] getHelpResponse(String userText, String sessionId) {
        return getHelpResponse(userText, sessionId, null);
    }

    public String[] getHelpResponse(String userText, String sessionId, UUID userId) {
        String[] res = getHelpResponse(userText, sessionId, userId, null);
        return new String[]{res[0], res[1]};
    }

    /**
     * Returns {urdu, english, localized} matching {@code targetLanguage}.
     */
    public String[] getHelpResponse(String userText, String sessionId, UUID userId, String targetLanguage) {
        log.info("Getting RAG-enriched help response for: \"{}\" (lang={})", userText, targetLanguage);
        try {
            RagContext rag = ragPipelineService != null
                    ? ragPipelineService.retrieveContext(userText, userId, sessionId, 5)
                    : RagContext.empty();

            String prompt = HELP_SYSTEM_PROMPT;
            boolean extraLang = isExtraLanguage(targetLanguage);
            if (extraLang) {
                prompt = prompt + "\n\nCRITICAL: The user spoke in " + describeLanguage(targetLanguage)
                        + ". Also include a \"localized\" field in your JSON containing your natural reply in "
                        + describeLanguage(targetLanguage) + " script: "
                        + "{\"urdu\": \"...\", \"english\": \"...\", \"localized\": \"...\"}";
            }
            if (!rag.formattedPromptBlock().isBlank()) {
                prompt = prompt + "\n\n" + rag.formattedPromptBlock();
            }

            String content = llm.chat(prompt, userText, 0.7, 380);
            JsonNode node = objectMapper.readTree(content);
            String urdu = node.has("urdu") ? node.get("urdu").asText() : getFallbackUrdu();
            String english = node.has("english") ? node.get("english").asText() : getFallbackEnglish();
            String localized = extraLang && node.has("localized")
                    ? node.get("localized").asText()
                    : ("en".equalsIgnoreCase(targetLanguage) ? english : urdu);
            return new String[]{urdu, english, localized};
        } catch (Exception e) {
            log.warn("Help response failed ({}), using template", e.getMessage());
            String ur = getFallbackUrdu();
            String en = getFallbackEnglish();
            String loc = "en".equalsIgnoreCase(targetLanguage) ? en : ur;
            return new String[]{ur, en, loc};
        }
    }

    public Map<String, String> getDailyTip() {
        log.info("Generating daily tip via hybrid LLM");
        try {
            String content = llm.chat(TIP_SYSTEM_PROMPT, "Generate today's farming tip", 0.8, 300);
            JsonNode node = objectMapper.readTree(content);
            return Map.of(
                    "titleUr", getTextSafe(node, "titleUr", "آج کی زرعی ٹپ"),
                    "titleEn", getTextSafe(node, "titleEn", "Today's Farming Tip"),
                    "tipUr", getTextSafe(node, "tipUr", "اپنی فصل کی دیکھ بھال کریں"),
                    "tipEn", getTextSafe(node, "tipEn", "Take good care of your crops"),
                    "category", getTextSafe(node, "category", "market")
            );
        } catch (Exception e) {
            log.warn("Daily tip failed ({}), using template", e.getMessage());
            return getFallbackTip();
        }
    }

    public String[] getFarmingAdvice(String userQuery, String cropName, Map<String, Object> context) {
        return getFarmingAdvice(userQuery, cropName, context, null, null);
    }

    public String[] getFarmingAdvice(
            String userQuery,
            String cropName,
            Map<String, Object> context,
            UUID userId,
            String sessionId) {
        String[] res = getFarmingAdvice(userQuery, cropName, context, userId, sessionId, null);
        return new String[]{res[0], res[1]};
    }

    /**
     * Returns {urdu, english, localized} tailored to {@code targetLanguage}.
     */
    public String[] getFarmingAdvice(
            String userQuery,
            String cropName,
            Map<String, Object> context,
            UUID userId,
            String sessionId,
            String targetLanguage) {
        log.info("Getting farming advice | crop={} | lang={} | contextKeys={}", cropName, targetLanguage, context.keySet());

        StringBuilder contextStr = new StringBuilder();
        context.forEach((k, v) -> contextStr.append("- ").append(k).append(": ").append(v).append("\n"));

        String ragQuery = userQuery + (cropName != null && !cropName.isBlank() ? " " + cropName : "");
        RagContext rag = ragPipelineService != null
                ? ragPipelineService.retrieveContext(ragQuery, userId, sessionId, 5)
                : RagContext.empty();

        if (!rag.sourceTitles().isEmpty()) {
            context.put("ragSources", rag.sourceTitles());
        }

        String ragSection = rag.formattedPromptBlock().isBlank()
                ? ""
                : "\n\n" + rag.formattedPromptBlock();

        boolean extraLang = isExtraLanguage(targetLanguage);
        String localizedRule = extraLang
                ? "\n                8. Also include a \"localized\" field with your advice written naturally in " + describeLanguage(targetLanguage) + " script"
                : "";
        String localizedJsonField = extraLang
                ? "\n                  \"localized\": \"Advice in " + describeLanguage(targetLanguage) + " (2-3 sentences)\","
                : "";

        String systemPrompt = """
                You are an experienced agricultural advisor for Pakistani farmers with 20+ years
                of experience. You provide PRACTICAL, ACTIONABLE advice in simple language.

                === Farmer's Context ===
                %s%s

                === Response Guidelines ===
                1. Give SPECIFIC advice, not generic tips
                2. Mention current prices if available in context
                3. Consider the current season (%s) and any remembered user/project context
                4. Recommend concrete actions (e.g., "wait 2 weeks", "sell now", "irrigate daily")
                5. Warn about common risks (weather, pests, price drops)
                6. Keep response SHORT (2-3 sentences, farmer-friendly)
                7. If Urdu Roman requested, use Urdu Roman script (not Devanagari)%s

                === Response Format (JSON only) ===
                {%s
                  "urdu": "Urdu Roman advice (2-3 sentences)",
                  "english": "English advice (2-3 sentences)",
                  "confidence": 0.0-1.0,
                  "actionable": true
                }
                """.formatted(contextStr.toString(), ragSection, context.getOrDefault("season", "unknown"), localizedRule, localizedJsonField);

        try {
            String content = llm.chat(systemPrompt, userQuery, 0.7, 450);
            JsonNode node = objectMapper.readTree(content);
            String urdu = node.has("urdu") ? node.get("urdu").asText() : getFallbackAdviceUrdu();
            String english = node.has("english") ? node.get("english").asText() : getFallbackAdviceEnglish();
            String localized = extraLang && node.has("localized")
                    ? node.get("localized").asText()
                    : ("en".equalsIgnoreCase(targetLanguage) ? english : urdu);
            return new String[]{urdu, english, localized};
        } catch (Exception e) {
            log.warn("Farming advice failed ({}), using template", e.getMessage());
            String ur = getFallbackAdviceUrdu();
            String en = getFallbackAdviceEnglish();
            String loc = "en".equalsIgnoreCase(targetLanguage) ? en : ur;
            return new String[]{ur, en, loc};
        }
    }

    private boolean isExtraLanguage(String targetLanguage) {
        if (targetLanguage == null || targetLanguage.isBlank()) return false;
        String lower = targetLanguage.trim().toLowerCase();
        return !"en".equals(lower) && !"ur".equals(lower);
    }

    private String describeLanguage(String code) {
        if (code == null) return "English";
        return switch (code.trim().toLowerCase()) {
            case "sd" -> "Sindhi (سنڌي)";
            case "pa" -> "Punjabi (Shahmukhi)";
            case "ps" -> "Pashto (پښتو)";
            case "ur" -> "Urdu (اردو)";
            default -> "English";
        };
    }

    // ══════════════════════════════════════════════════════════
    // TEMPLATE FALLBACKS (last resort — always available)
    // ══════════════════════════════════════════════════════════

    private String getFallbackUrdu() {
        return "یہ سمجھ نہیں آیا۔ پوچھ سکتے ہیں: 'گندم کی قیمت'، 'فصل بیچنی ہے'، یا 'والیٹ دکھاؤ'";
    }

    private String getFallbackEnglish() {
        return "I didn't understand that. Try asking: 'wheat price', 'sell my crop', or 'show wallet'";
    }

    private Map<String, String> getFallbackTip() {
        return Map.of(
                "titleUr", "گندم کی قیمت",
                "titleEn", "Wheat Market Update",
                "tipUr", "اس ہفتے گندم کی مانگ زیادہ ہے۔ اچھی قیمت مل سکتی ہے۔",
                "tipEn", "Wheat demand is high this week. You may get a good price.",
                "category", "market"
        );
    }

    private String getFallbackAdviceUrdu() {
        return "آپ کی فصل کے لیے موجودہ مارکیٹ ریٹ اور موسم کو مدنظر رکھتے ہوئے، " +
               "مقامی منڈی میں تازہ قیمتیں چیک کریں اور مناسب وقت پر فروخت کریں۔";
    }

    private String getFallbackAdviceEnglish() {
        return "Considering current market rates and season, check your local mandi " +
               "for fresh prices and sell at the right time.";
    }

    private String getTextSafe(JsonNode node, String field, String fallback) {
        return node.has(field) ? node.get(field).asText(fallback) : fallback;
    }
}