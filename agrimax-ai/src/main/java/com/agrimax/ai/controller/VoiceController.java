package com.agrimax.ai.controller;

import com.agrimax.ai.dto.request.VoiceCommandRequest;
import com.agrimax.ai.rag.service.RagPipelineService;
import com.agrimax.ai.service.CommandRouterService;
import com.agrimax.ai.service.IntentDetectionService;
import com.agrimax.ai.service.ResponseLocalizerService;
import com.agrimax.ai.service.SpeechToTextService;
import com.agrimax.ai.tts.VoiceResponseEnricher;
import com.agrimax.common.dto.ApiResponse;
import com.agrimax.common.voice.CommandResult;
import com.agrimax.common.voice.UIAction;
import com.agrimax.common.voice.VoiceIntent;
import com.agrimax.identity.entity.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/voice")
@RequiredArgsConstructor
public class VoiceController {

    private final SpeechToTextService sttService;
    private final IntentDetectionService intentService;
    private final CommandRouterService routerService;
    private final VoiceResponseEnricher voiceEnricher;
    private final RagPipelineService ragPipelineService;
    private final ResponseLocalizerService responseLocalizerService;

    @PostMapping("/command")
    public ResponseEntity<ApiResponse<Map<String, Object>>> processVoiceCommand(
            @Valid @RequestBody VoiceCommandRequest request,
            @AuthenticationPrincipal User user) {   // 🆕 null if anonymous

        // Step 1: STT
        String transcript = sttService.transcribe(request.transcript());

        // Step 2: Resolve identity
        String sessionId;
        UUID userId = null;
        String role = null;
        String preferredMode = null;

        if (user != null) {
            userId = user.getId();
            sessionId = userId.toString();
            role = user.getRole();
            preferredMode = user.getPreferredMode() != null
                    ? user.getPreferredMode().name() : null;
        } else {
            sessionId = (request.sessionId() != null && !request.sessionId().isBlank())
                    ? request.sessionId()
                    : "anonymous";
        }

        // Step 3: Intent detection (role-aware)
        VoiceIntent intent = intentService.detectIntent(transcript, sessionId, role);
        log.info("Voice — intent={} conf={} lang={} role={} session={}",
                intent.intent(), intent.confidence(), intent.language(),
                role != null ? role : "ANON", sessionId);

        // Step 4: Inject session + context + detected language
        String effectiveLang = responseLocalizerService.normalizeLang(intent.language());

        Map<String, Object> params = new HashMap<>(
                intent.parameters() != null ? intent.parameters() : Map.of());
        params.put("sessionId", sessionId);
        params.put("raw_text", transcript);
        params.put("language", effectiveLang);

        if (request.contextPostId() != null && !request.contextPostId().isBlank()) {
            params.put("postId", request.contextPostId());
        }
        if (request.contextBidId() != null && !request.contextBidId().isBlank()) {
            params.put("bidId", request.contextBidId());
        }
        if (request.contextDealId() != null && !request.contextDealId().isBlank()) {
            params.put("dealId", request.contextDealId());
        }

        VoiceIntent enriched = new VoiceIntent(
                intent.intent(), params, effectiveLang, intent.confidence());

        // Step 5: Route
        CommandResult result = routerService.route(enriched, userId);

        // Step 5b: Localize spoken response to detected language
        String spokenText = responseLocalizerService.localize(result, effectiveLang);

        // Step 5c: Persist turn & distill RAG memory
        ragPipelineService.recordTurnAndMemorize(
                sessionId, userId, transcript,
                result.messageEn(), result.messageUr(),
                intent.intent(), effectiveLang);

        // Step 6: Build response
        Map<String, Object> responseData = new HashMap<>();
        responseData.put("intent", intent.intent());
        responseData.put("confidence", intent.confidence());
        responseData.put("language", effectiveLang);
        responseData.put("detectedLanguage", effectiveLang);
        responseData.put("spokenText", spokenText);
        responseData.put("messageLocalized", spokenText);
        responseData.put("uiAction", toUiActionMap(result.uiAction()));

        // Expose role + preferredMode so frontend can adapt UI
        String effectiveUserRole = role;
        if ((effectiveUserRole == null || effectiveUserRole.isBlank())
                && result.data() instanceof Map<?, ?> dataMap
                && dataMap.get("role") instanceof String resolvedRole
                && !resolvedRole.isBlank()) {
            effectiveUserRole = resolvedRole;
        }
        responseData.put("userRole", effectiveUserRole != null ? effectiveUserRole : "ANONYMOUS");
        responseData.put("preferredMode", preferredMode != null ? preferredMode : "VOICE");

        if (result.data() != null) {
            responseData.put("result", result.data());
        }

        // Step 7: TTS
        var audio = voiceEnricher.enrichText(spokenText, effectiveLang);
        if (audio.available()) {
            responseData.put("audio", Map.of(
                    "base64", audio.audioBase64(),
                    "format", audio.format(),
                    "voiceId", audio.voiceId()));
        }

        // Step 8: Return
        if (result.success()) {
            return ResponseEntity.ok(ApiResponse.success(
                    responseData, result.messageEn(), result.messageUr()));
        }
        return ResponseEntity.ok(
                ApiResponse.<Map<String, Object>>builder()
                        .success(false)
                        .data(responseData)
                        .messageEn(result.messageEn())
                        .messageUr(result.messageUr())
                        .build());
    }

    @PostMapping("/tts")
    public ResponseEntity<ApiResponse<Map<String, Object>>> synthesizeSpeech(
            @RequestBody Map<String, String> body) {
        String text = body != null ? body.get("text") : null;
        String language = body != null ? body.getOrDefault("language", "en") : "en";
        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(
                    ApiResponse.error("EMPTY_TEXT", "Text is required for TTS", "آواز کے لیے متن درکار ہے"));
        }

        String normLang = responseLocalizerService.normalizeLang(language);
        var audio = voiceEnricher.enrichText(text, normLang);
        if (!audio.available()) {
            return ResponseEntity.ok(ApiResponse.error(
                    "TTS_UNAVAILABLE",
                    "Server TTS is currently unavailable",
                    "سرور آواز اس وقت دستیاب نہیں ہے"));
        }

        return ResponseEntity.ok(ApiResponse.success(
                Map.of(
                        "base64", audio.audioBase64(),
                        "format", audio.format(),
                        "voiceId", audio.voiceId()
                ),
                "Audio ready",
                "آواز تیار ہے"
        ));
    }

    private Map<String, Object> toUiActionMap(UIAction uiAction) {
        if (uiAction == null) return Map.of("type", "NONE");
        Map<String, Object> m = new HashMap<>();
        m.put("type", uiAction.type() != null ? uiAction.type().name() : "NONE");
        if (uiAction.target() != null) m.put("target", uiAction.target());
        if (uiAction.params() != null && !uiAction.params().isEmpty())
            m.put("params", uiAction.params());
        return m;
    }
}