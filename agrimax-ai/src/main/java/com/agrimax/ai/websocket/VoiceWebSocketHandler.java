package com.agrimax.ai.websocket;

import com.agrimax.ai.dto.request.AudioInput;
import com.agrimax.ai.dto.response.TranscriptionResult;
import com.agrimax.ai.rag.service.RagPipelineService;
import com.agrimax.ai.service.CommandRouterService;
import com.agrimax.ai.service.DialogSlotManager;
import com.agrimax.ai.service.IntentDetectionService;
import com.agrimax.ai.service.LanguageDetector;
import com.agrimax.ai.service.ResponseLocalizerService;
import com.agrimax.ai.service.SpeechToTextService;
import com.agrimax.ai.tts.VoiceResponseEnricher;
import com.agrimax.common.voice.CommandResult;
import com.agrimax.common.voice.UIAction;
import com.agrimax.common.voice.VoiceIntent;
import com.agrimax.identity.entity.User;
import com.agrimax.identity.repository.UserRepository;
import com.agrimax.identity.service.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Advanced continuous voice WebSocket handler.
 *
 * <p>Supports push-to-talk ('start'/'audio_end') and hands-free continuous VAD
 * ('start_continuous'/'utterance_end'), multi-turn slot filling, barge-in
 * interruption, and 4-digit Voice PIN confirmation for financial actions.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VoiceWebSocketHandler extends AbstractWebSocketHandler {

    private static final long MAX_AUDIO_BYTES = 10L * 1024 * 1024;

    private final SpeechToTextService sttService;
    private final IntentDetectionService intentService;
    private final CommandRouterService routerService;
    private final VoiceResponseEnricher voiceEnricher;
    private final DialogSlotManager dialogSlotManager;
    private final RagPipelineService ragPipelineService;
    private final LanguageDetector languageDetector;
    private final ResponseLocalizerService responseLocalizerService;
    private final ObjectMapper objectMapper;
    private final JwtService jwtService;
    private final UserRepository userRepository;

    @Qualifier("voiceWsExecutor")
    private final ThreadPoolTaskExecutor executor;

    private final Map<String, VoiceSession> sessions = new ConcurrentHashMap<>();

    // ═══════════════════════════════════════════════════════
    // LIFECYCLE
    // ═══════════════════════════════════════════════════════

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        log.info("🔌 WS connected: {}", socket.getId());
        sendJson(socket, Map.of(
                "type", "connected",
                "socketId", socket.getId(),
                "continuousSupported", true));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        VoiceSession session = sessions.remove(socket.getId());
        if (session != null) {
            session.clearPendingDialog();
            session.setState(VoiceSessionState.ENDED);
        }
        log.info("🔌 WS closed: {} ({})", socket.getId(), status);
    }

    // ═══════════════════════════════════════════════════════
    // BINARY FRAMES = audio chunks
    // ═══════════════════════════════════════════════════════

    @Override
    protected void handleBinaryMessage(WebSocketSession socket, BinaryMessage message) {
        VoiceSession session = sessions.get(socket.getId());
        if (session == null || session.getState() == VoiceSessionState.ENDED) {
            log.debug("Dropping binary frame — no active session");
            return;
        }
        VoiceSessionState state = session.getState();
        if (state != VoiceSessionState.LISTENING
                && state != VoiceSessionState.CONTINUOUS_LISTENING
                && state != VoiceSessionState.AWAITING_CONFIRMATION) {
            log.debug("Dropping binary frame — state is {}", state);
            return;
        }

        ByteBuffer buf = message.getPayload();
        byte[] chunk = new byte[buf.remaining()];
        buf.get(chunk);

        if (session.currentAudioSize() + chunk.length > MAX_AUDIO_BYTES) {
            sendError(socket, "AUDIO_TOO_LARGE", "Audio buffer exceeded 10 MB limit");
            session.drainAudio();
            return;
        }
        session.addAudioChunk(chunk);
    }

    // ═══════════════════════════════════════════════════════
    // TEXT FRAMES = control messages
    // ═══════════════════════════════════════════════════════

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        try {
            JsonNode node = objectMapper.readTree(message.getPayload());
            String type = node.path("type").asText();
            log.debug("WS msg [{}] type={}", socket.getId(), type);

            switch (type) {
                case "start"                    -> handleStart(socket, node, false);
                case "start_continuous"         -> handleStart(socket, node, true);
                case "audio_end", "utterance_end" -> handleAudioEnd(socket, node);
                case "interrupt"                -> handleInterrupt(socket);
                case "playback_done"            -> handlePlaybackDone(socket);
                case "stop"                     -> handleStop(socket);
                case "cancel"                   -> handleCancel(socket);
                default                         -> sendError(socket, "UNKNOWN_TYPE", "Unknown type: " + type);
            }
        } catch (Exception e) {
            log.error("WS text msg error", e);
            sendError(socket, "PARSE_ERROR", "Could not parse message");
        }
    }

    // ═══════════════════════════════════════════════════════
    // START (Push-to-talk or Continuous VAD)
    // ═══════════════════════════════════════════════════════

    private void handleStart(WebSocketSession socket, JsonNode node, boolean continuous) {
        String sessionId = node.path("sessionId").asText(null);
        String rawHint = node.path("languageHint").asText(null);
        String languageHint = (rawHint == null || rawHint.isBlank() || "auto".equalsIgnoreCase(rawHint))
                ? null : rawHint.trim();
        String token = node.path("token").asText(null);

        UUID userId = null;
        String role = null;

        if (token != null && !token.isBlank()) {
            try {
                if (jwtService.isAccessToken(token)) {
                    userId = jwtService.getUserId(token);
                    var userOpt = userRepository.findById(userId);
                    if (userOpt.isPresent()) {
                        var user = userOpt.get();
                        if (user.isEnabled()) {
                            role = user.getRole();
                            log.info("WS auth: userId={} role={}", userId, role);
                        } else {
                            log.warn("WS auth: userId={} is disabled — proceeding anonymous", userId);
                            userId = null;
                        }
                    } else {
                        log.warn("WS auth: userId={} not found — proceeding anonymous", userId);
                        userId = null;
                    }
                }
            } catch (Exception e) {
                log.debug("WS token validation failed: {}", e.getMessage());
            }
        }

        if (sessionId == null || sessionId.isBlank()) {
            sessionId = userId != null ? userId.toString() : "ws-" + socket.getId();
        }

        VoiceSession session = new VoiceSession(
                socket.getId(), sessionId, userId, languageHint, token);
        session.setRole(role);
        session.setContinuousMode(continuous);

        VoiceSessionState initialState = continuous
                ? VoiceSessionState.CONTINUOUS_LISTENING
                : VoiceSessionState.LISTENING;
        session.setState(initialState);
        sessions.put(socket.getId(), session);

        log.info("▶️ Voice session started: {} (sessionId={}, role={}, continuous={})",
                socket.getId(), sessionId, role != null ? role : "ANON", continuous);

        sendState(socket, initialState);
    }

    // ═══════════════════════════════════════════════════════
    // AUDIO_END / UTTERANCE_END → run pipeline async
    // ═══════════════════════════════════════════════════════

    private void handleAudioEnd(WebSocketSession socket, JsonNode node) {
        VoiceSession session = sessions.get(socket.getId());
        if (session == null) {
            sendError(socket, "NO_SESSION", "Send 'start' or 'start_continuous' first");
            return;
        }
        VoiceSessionState state = session.getState();
        if (state != VoiceSessionState.LISTENING
                && state != VoiceSessionState.CONTINUOUS_LISTENING
                && state != VoiceSessionState.AWAITING_CONFIRMATION) {
            log.debug("Ignoring audio_end — state is {}", state);
            return;
        }

        byte[] audio = session.drainAudio();
        if (audio.length == 0) {
            if (session.isContinuousMode()) {
                resetToListening(socket, session);
            } else {
                sendError(socket, "EMPTY_AUDIO", "No audio received");
            }
            return;
        }

        String mimeType = node.path("mimeType").asText("audio/webm");
        session.setProcessing(true);
        session.setInterrupted(false);
        session.setState(VoiceSessionState.PROCESSING);
        sendState(socket, VoiceSessionState.PROCESSING);

        executor.execute(() -> processUtterance(socket, session, audio, mimeType));
    }

    // ═══════════════════════════════════════════════════════
    // PIPELINE
    // ═══════════════════════════════════════════════════════

    private void processUtterance(WebSocketSession socket, VoiceSession session,
                                  byte[] audio, String mimeType) {
        long start = System.currentTimeMillis();
        try {
            if (!socket.isOpen()) return;

            // ── STT ──
            AudioInput input = new AudioInput(
                    audio, "utterance." + ext(mimeType), mimeType, session.getLanguageHint());
            TranscriptionResult tr = sttService.transcribeAudio(input);
            String transcript = tr.text();
            log.info("🎤 [{}] → \"{}\" ({})", session.getSocketId(), transcript, tr.language());

            if (transcript == null || transcript.isBlank()) {
                if (!session.isContinuousMode()) {
                    sendError(socket, "EMPTY_TRANSCRIPT", "Could not understand audio");
                }
                resetToListening(socket, session);
                return;
            }

            if (session.isInterrupted()) {
                handleBargeInAbort(socket, session);
                return;
            }

            var textLang = languageDetector.detect(transcript);
            String effectiveLang = languageDetector.resolveEffectiveLanguage(tr.language(), textLang);

            // ── 1. VOICE PIN / CONFIRMATION TURN ──
            if (session.isAwaitingConfirmation()) {
                String pinHash = session.getUserId() == null ? null :
                        userRepository.findById(session.getUserId())
                                .map(User::getVoicePinHash).orElse(null);

                if (dialogSlotManager.verifySpokenConfirmation(transcript, pinHash)) {
                    String confirmedIntent = session.getPendingIntent();
                    Map<String, Object> confirmedParams = new HashMap<>(session.getPendingSlots());
                    confirmedParams.put("sessionId", session.getSessionId());
                    confirmedParams.put("raw_text", transcript);
                    confirmedParams.put("language", effectiveLang);
                    session.clearPendingDialog();

                    VoiceIntent confirmed = new VoiceIntent(confirmedIntent, confirmedParams, effectiveLang, 1.0);
                    CommandResult result = routerService.route(confirmed, session.getUserId());
                    deliverCommandResult(socket, session, result, confirmedIntent, 1.0, effectiveLang, transcript, start);
                } else {
                    session.clearPendingDialog();
                    deliverDialogPrompt(socket, session,
                            "Confirmation cancelled.",
                            "تصدیق منسوخ کر دی گئی ہے۔",
                            effectiveLang, transcript, false);
                }
                return;
            }

            // ── 2. INTENT DETECTION ──
            VoiceIntent intent = intentService.detectIntent(
                    transcript, session.getSessionId(), session.getRole());
            log.info("🧠 [{}] intent={} conf={} lang={}",
                    session.getSocketId(), intent.intent(),
                    intent.confidence(), effectiveLang);

            Map<String, Object> params = new HashMap<>(
                    intent.parameters() != null ? intent.parameters() : Map.of());

            // ── 3. MULTI-TURN SLOT FILLING ──
            Optional<String> missingSlot = dialogSlotManager.mergeAndFindMissingSlot(
                    session, intent.intent(), params);
            if (missingSlot.isPresent()) {
                String promptEn = dialogSlotManager.buildSlotPrompt(missingSlot.get(), "en");
                String promptUr = dialogSlotManager.buildSlotPrompt(missingSlot.get(), "ur");
                deliverDialogPrompt(socket, session, promptEn, promptUr, effectiveLang, transcript, false);
                return;
            }

            String effectiveIntent = session.getPendingIntent() != null
                    ? session.getPendingIntent() : intent.intent();
            Map<String, Object> mergedParams = session.getPendingSlots().isEmpty()
                    ? params : new HashMap<>(session.getPendingSlots());
            mergedParams.put("sessionId", session.getSessionId());
            mergedParams.put("raw_text", transcript);
            mergedParams.put("language", effectiveLang);

            // ── 4. FINANCIAL VOICE PIN GATE ──
            if (dialogSlotManager.isFinancialIntent(effectiveIntent)) {
                session.setAwaitingConfirmation(true);
                String confirmEn = dialogSlotManager.buildFinancialConfirmPrompt(effectiveIntent, mergedParams, "en");
                String confirmUr = dialogSlotManager.buildFinancialConfirmPrompt(effectiveIntent, mergedParams, "ur");
                deliverDialogPrompt(socket, session, confirmEn, confirmUr, effectiveLang, transcript, true);
                return;
            }

            session.clearPendingDialog();
            VoiceIntent enriched = new VoiceIntent(
                    effectiveIntent, mergedParams, effectiveLang, intent.confidence());

            // ── 5. ROUTE ──
            CommandResult result = routerService.route(enriched, session.getUserId());

            if (session.isInterrupted()) {
                handleBargeInAbort(socket, session);
                return;
            }

            deliverCommandResult(socket, session, result, effectiveIntent,
                    intent.confidence(), effectiveLang, transcript, start);

        } catch (Exception e) {
            log.error("❌ [{}] Pipeline error: {}", session.getSocketId(), e.getMessage(), e);
            sendError(socket, "PIPELINE_ERROR", "Could not process audio");
            resetToListening(socket, session);
        } finally {
            session.setProcessing(false);
        }
    }

    private void deliverDialogPrompt(WebSocketSession socket, VoiceSession session,
                                     String messageEn, String messageUr,
                                     String language, String transcript, boolean awaitingConfirm) {
        String effectiveLang = responseLocalizerService.normalizeLang(language);
        String spokenText = responseLocalizerService.localizeText(messageEn, messageUr, effectiveLang);
        var audioPayload = voiceEnricher.enrichText(spokenText, effectiveLang);

        Map<String, Object> response = new HashMap<>();
        response.put("type", "response");
        response.put("success", true);
        response.put("awaitingConfirmation", awaitingConfirm);
        response.put("language", effectiveLang);
        response.put("detectedLanguage", effectiveLang);
        response.put("spokenText", spokenText);
        response.put("messageLocalized", spokenText);
        response.put("transcript", transcript);
        response.put("messageEn", messageEn);
        response.put("messageUr", messageUr);
        if (audioPayload.available()) {
            response.put("audio", Map.of(
                    "base64", audioPayload.audioBase64(),
                    "format", audioPayload.format(),
                    "voiceId", audioPayload.voiceId()));
        }
        sendJson(socket, response);

        if (audioPayload.available()) {
            session.setState(VoiceSessionState.SPEAKING);
            sendState(socket, VoiceSessionState.SPEAKING);
        } else if (awaitingConfirm) {
            session.setState(VoiceSessionState.AWAITING_CONFIRMATION);
            sendState(socket, VoiceSessionState.AWAITING_CONFIRMATION);
        } else {
            resetToListening(socket, session);
        }
    }

    private void deliverCommandResult(WebSocketSession socket, VoiceSession session,
                                      CommandResult result, String intentName, double confidence,
                                      String language, String transcript, long startMs) {
        String effectiveLang = responseLocalizerService.normalizeLang(language);
        String spokenText = responseLocalizerService.localize(result, effectiveLang);

        ragPipelineService.recordTurnAndMemorize(
                session.getSessionId(), session.getUserId(), transcript,
                result.messageEn(), result.messageUr(), intentName, effectiveLang);

        boolean sessionEnd = result.uiAction() != null
                && result.uiAction().type() == UIAction.ActionType.STOP_LISTENING;

        var audioPayload = voiceEnricher.enrichText(spokenText, effectiveLang);

        Map<String, Object> response = new HashMap<>();
        response.put("type", "response");
        response.put("success", result.success());
        response.put("intent", intentName);
        response.put("confidence", confidence);
        response.put("language", effectiveLang);
        response.put("detectedLanguage", effectiveLang);
        response.put("spokenText", spokenText);
        response.put("messageLocalized", spokenText);
        response.put("transcript", transcript);
        response.put("messageEn", result.messageEn());
        response.put("messageUr", result.messageUr());
        response.put("uiAction", toUiActionMap(result.uiAction()));
        if (result.data() != null) response.put("result", result.data());
        if (audioPayload.available()) {
            response.put("audio", Map.of(
                    "base64", audioPayload.audioBase64(),
                    "format", audioPayload.format(),
                    "voiceId", audioPayload.voiceId()));
        }
        sendJson(socket, response);

        long elapsed = System.currentTimeMillis() - startMs;
        log.info("✅ [{}] response in {}ms (audio={})",
                session.getSocketId(), elapsed, audioPayload.available());

        if (sessionEnd) {
            session.setContinuousMode(false);
            session.setState(VoiceSessionState.ENDED);
            sendJson(socket, Map.of("type", "session_ended", "reason", "user_stop"));
            safeClose(socket, CloseStatus.NORMAL);
        } else if (audioPayload.available()) {
            session.setState(VoiceSessionState.SPEAKING);
            sendState(socket, VoiceSessionState.SPEAKING);
        } else {
            resetToListening(socket, session);
        }
    }

    private void handleBargeInAbort(WebSocketSession socket, VoiceSession session) {
        log.info("⚡ [{}] Interrupted — discarding response", session.getSocketId());
        session.setInterrupted(false);
        session.setProcessing(false);
        resetToListening(socket, session);
    }

    // ═══════════════════════════════════════════════════════
    // INTERRUPT / PLAYBACK_DONE / STOP / CANCEL
    // ═══════════════════════════════════════════════════════

    private void handleInterrupt(WebSocketSession socket) {
        VoiceSession session = sessions.get(socket.getId());
        if (session == null) return;
        log.info("⚡ [{}] Interrupt (state={})", session.getSocketId(), session.getState());

        if (session.getState() == VoiceSessionState.SPEAKING) {
            session.drainAudio();
            resetToListening(socket, session);
        } else if (session.getState() == VoiceSessionState.PROCESSING) {
            session.setInterrupted(true);
            VoiceSessionState next = session.isContinuousMode()
                    ? VoiceSessionState.CONTINUOUS_LISTENING
                    : VoiceSessionState.LISTENING;
            sendState(socket, next);
        }
    }

    private void handlePlaybackDone(WebSocketSession socket) {
        VoiceSession session = sessions.get(socket.getId());
        if (session == null) return;
        if (session.getState() == VoiceSessionState.SPEAKING) {
            if (session.isAwaitingConfirmation()) {
                session.setState(VoiceSessionState.AWAITING_CONFIRMATION);
                sendState(socket, VoiceSessionState.AWAITING_CONFIRMATION);
            } else {
                resetToListening(socket, session);
            }
        }
    }

    private void handleStop(WebSocketSession socket) {
        VoiceSession session = sessions.get(socket.getId());
        if (session == null) { safeClose(socket, CloseStatus.NORMAL); return; }
        log.info("🛑 [{}] Client requested stop", session.getSocketId());
        session.setContinuousMode(false);
        session.clearPendingDialog();
        session.setState(VoiceSessionState.ENDED);
        sendJson(socket, Map.of("type", "session_ended", "reason", "client_stop"));
        safeClose(socket, CloseStatus.NORMAL);
    }

    private void handleCancel(WebSocketSession socket) {
        VoiceSession session = sessions.get(socket.getId());
        if (session == null) return;
        session.clearPendingDialog();
        session.drainAudio();
        resetToListening(socket, session);
    }

    // ═══════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════

    private void resetToListening(WebSocketSession socket, VoiceSession session) {
        if (session.getState() == VoiceSessionState.ENDED) return;
        VoiceSessionState target = session.isContinuousMode()
                ? VoiceSessionState.CONTINUOUS_LISTENING
                : VoiceSessionState.LISTENING;
        session.setState(target);
        sendState(socket, target);
    }

    private void sendState(WebSocketSession socket, VoiceSessionState state) {
        sendJson(socket, Map.of("type", "state", "state", state.name()));
    }

    private void sendError(WebSocketSession socket, String code, String message) {
        sendJson(socket, Map.of("type", "error", "code", code, "message", message));
    }

    private void sendJson(WebSocketSession socket, Map<String, Object> payload) {
        if (!socket.isOpen()) return;
        VoiceSession session = sessions.get(socket.getId());
        Object lock = session != null ? session.getSendLock() : socket;
        try {
            String json = objectMapper.writeValueAsString(payload);
            synchronized (lock) {
                if (socket.isOpen()) {
                    socket.sendMessage(new TextMessage(json));
                }
            }
        } catch (IOException e) {
            log.error("WS send failed: {}", e.getMessage());
        }
    }

    private Map<String, Object> toUiActionMap(UIAction uiAction) {
        if (uiAction == null) return Map.of("type", "NONE");
        Map<String, Object> m = new HashMap<>();
        m.put("type", uiAction.type().name());
        if (uiAction.target() != null) m.put("target", uiAction.target());
        if (uiAction.params() != null && !uiAction.params().isEmpty()) {
            m.put("params", uiAction.params());
        }
        return m;
    }

    private void safeClose(WebSocketSession socket, CloseStatus status) {
        try { if (socket.isOpen()) socket.close(status); }
        catch (IOException ignored) {}
    }

    private String ext(String mime) {
        if (mime == null) return "webm";
        if (mime.contains("wav")) return "wav";
        if (mime.contains("mp3") || mime.contains("mpeg")) return "mp3";
        if (mime.contains("ogg")) return "ogg";
        if (mime.contains("m4a") || mime.contains("mp4")) return "m4a";
        return "webm";
    }
}