package com.agrimax.ai.controller;

import com.agrimax.ai.dto.request.AudioInput;
import com.agrimax.ai.dto.response.TranscriptionResult;
import com.agrimax.ai.rag.service.RagPipelineService;
import com.agrimax.ai.service.CommandRouterService;
import com.agrimax.ai.service.IntentDetectionService;
import com.agrimax.ai.service.LanguageDetector;
import com.agrimax.ai.service.ResponseLocalizerService;
import com.agrimax.ai.service.SpeechToTextService;
import com.agrimax.ai.tts.VoiceResponseEnricher;
import com.agrimax.common.dto.ApiResponse;
import com.agrimax.common.voice.CommandResult;
import com.agrimax.common.voice.UIAction;
import com.agrimax.common.voice.VoiceIntent;
import com.agrimax.identity.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/voice")
@RequiredArgsConstructor
public class AudioController {

    private final SpeechToTextService sttService;
    private final IntentDetectionService intentService;
    private final CommandRouterService routerService;
    private final VoiceResponseEnricher voiceEnricher;
    private final RagPipelineService ragPipelineService;
    private final LanguageDetector languageDetector;
    private final ResponseLocalizerService responseLocalizerService;

    @PostMapping(value = "/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<Map<String, Object>>> processAudioCommand(
            @RequestParam("audio") MultipartFile audio,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            @RequestParam(value = "languageHint", required = false) String languageHint,
            @AuthenticationPrincipal User user) {

        try {
            if (audio.isEmpty()) {
                return ResponseEntity.badRequest().body(
                        ApiResponse.error("EMPTY_AUDIO",
                                "Audio file is empty", "آڈیو فائل خالی ہے"));
            }

            String cleanHint = (languageHint == null || languageHint.isBlank()
                    || "auto".equalsIgnoreCase(languageHint)) ? null : languageHint.trim();

            AudioInput input = new AudioInput(
                    audio.getBytes(), audio.getOriginalFilename(),
                    audio.getContentType(), cleanHint);

            // Step 1: STT
            TranscriptionResult transcription = sttService.transcribeAudio(input);
            String transcript = transcription.text();

            // Step 2: Resolve identity
            String resolvedSessionId;
            UUID userId = null;
            String role = null;

            if (user != null) {
                userId = user.getId();
                resolvedSessionId = userId.toString();
                role = user.getRole();
            } else {
                resolvedSessionId = (sessionId != null && !sessionId.isBlank())
                        ? sessionId
                        : "anonymous-" + UUID.randomUUID();
            }

            // Step 3: Resolve spoken language + intent (role-aware)
            var textLang = languageDetector.detect(transcript);
            String effectiveLang = languageDetector.resolveEffectiveLanguage(
                    transcription.language(), textLang);

            VoiceIntent intent = intentService.detectIntent(
                    transcript, resolvedSessionId, role);

            // Step 4: Enrich params
            Map<String, Object> params = new HashMap<>(
                    intent.parameters() != null ? intent.parameters() : Map.of());
            params.put("sessionId", resolvedSessionId);
            params.put("raw_text", transcript);
            params.put("language", effectiveLang);
            VoiceIntent enriched = new VoiceIntent(
                    intent.intent(), params, effectiveLang, intent.confidence());

            // Step 5: Route
            CommandResult result = routerService.route(enriched, userId);

            // Step 5b: Localize spoken response to exact detected spoken language
            String spokenText = responseLocalizerService.localize(result, effectiveLang);

            // Step 5c: Persist turn & distill RAG memory
            ragPipelineService.recordTurnAndMemorize(
                    resolvedSessionId, userId, transcript,
                    result.messageEn(), result.messageUr(),
                    intent.intent(), effectiveLang);

            // Step 6: Response
            Map<String, Object> responseData = new HashMap<>();
            responseData.put("transcript", transcript);
            responseData.put("detectedLanguage", effectiveLang);
            responseData.put("language", effectiveLang);
            responseData.put("spokenText", spokenText);
            responseData.put("messageLocalized", spokenText);
            responseData.put("provider", transcription.provider());
            responseData.put("intent", intent.intent());
            responseData.put("confidence", intent.confidence());
            responseData.put("uiAction", toUiActionMap(result.uiAction()));
            String effectiveUserRole = role;
            if ((effectiveUserRole == null || effectiveUserRole.isBlank())
                    && result.data() instanceof Map<?, ?> dataMap
                    && dataMap.get("role") instanceof String resolvedRole
                    && !resolvedRole.isBlank()) {
                effectiveUserRole = resolvedRole;
            }
            responseData.put("userRole", effectiveUserRole != null ? effectiveUserRole : "ANONYMOUS");
            if (result.data() != null) responseData.put("result", result.data());

            var voiceAudio = voiceEnricher.enrichText(spokenText, effectiveLang);
            if (voiceAudio.available()) {
                responseData.put("audio", Map.of(
                        "base64", voiceAudio.audioBase64(),
                        "format", voiceAudio.format(),
                        "voiceId", voiceAudio.voiceId()));
            }

            return ResponseEntity.ok(
                    ApiResponse.<Map<String, Object>>builder()
                            .success(result.success())
                            .messageEn(result.messageEn())
                            .messageUr(result.messageUr())
                            .data(responseData)
                            .build());

        } catch (Exception e) {
            log.error("Audio command failed: {}", e.getMessage(), e);
            return ResponseEntity.ok(
                    ApiResponse.error("AUDIO_ERROR",
                            "Could not process your audio. Please try again.",
                            "آپ کی آڈیو پر عمل نہیں ہو سکا۔ دوبارہ کوشش کریں۔"));
        }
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