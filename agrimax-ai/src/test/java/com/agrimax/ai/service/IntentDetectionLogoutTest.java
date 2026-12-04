package com.agrimax.ai.service;

import com.agrimax.ai.cache.GeminiResponseCache;
import com.agrimax.ai.llm.GroqLlmProvider;
import com.agrimax.common.session.ConversationSessionManager;
import com.agrimax.common.voice.VoiceIntent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntentDetectionLogoutTest {

    private ConversationSessionManager sessionManager;
    private IntentDetectionService service;

    @BeforeEach
    void setUp() {
        sessionManager = new ConversationSessionManager();
        service = new IntentDetectionService(
                "test-key",
                "http://localhost:9999",
                "gemini-2.0-flash",
                new ObjectMapper(),
                mock(GeminiResponseCache.class),
                sessionManager,
                new LanguageDetector(),
                mock(GroqLlmProvider.class),
                null
        );
    }

    @Test
    void detectsExplicitLogoutCommandsAcrossLanguagesEvenAfterLoginTurn() {
        String sessionId = "user-logout-test";
        // Simulate a prior LOGIN turn in session context
        sessionManager.getOrCreate(sessionId).getContext().put("lastIntent", "LOGIN");
        sessionManager.getOrCreate(sessionId).getContext().put("awaitingOtp", true);

        String[] phrases = {
                "logout",
                "please log out",
                "sign out",
                "logout karo",
                "لاگ آؤٹ کرو",
                "لاگ آئوٽ ڪريو"
        };

        for (String phrase : phrases) {
            sessionManager.getOrCreate(sessionId).getContext().put("lastIntent", "LOGIN");
            VoiceIntent result = service.detectIntent(phrase, sessionId, "FARMER");
            assertEquals("LOGOUT", result.intent(), "Expected LOGOUT for phrase: " + phrase);
            assertFalse(sessionManager.getOrCreate(sessionId).getContext().containsKey("awaitingOtp"));
        }

        VoiceIntent buyerResult = service.detectIntent("please log out", sessionId, "BUYER");
        assertEquals("LOGOUT", buyerResult.intent());
    }

    @Test
    void doesNotMatchLoginAsLogout() {
        assertFalse(service.isExplicitLogoutCommand("login"));
        assertFalse(service.isExplicitLogoutCommand("log in 03001234567"));
        assertFalse(service.isExplicitLogoutCommand(""));
        assertFalse(service.isExplicitLogoutCommand(null));
    }
}
