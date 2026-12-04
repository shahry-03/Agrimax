package com.agrimax.identity.handler;

import com.agrimax.common.session.ConversationSession;
import com.agrimax.common.session.ConversationSessionManager;
import com.agrimax.common.voice.CommandResult;
import com.agrimax.identity.dto.AuthResponse;
import com.agrimax.identity.dto.VerifyOtpRequest;
import com.agrimax.identity.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class VerifyOtpCommandHandlerTest {

    private AuthService authService;
    private ConversationSessionManager sessionManager;
    private VerifyOtpCommandHandler handler;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        sessionManager = new ConversationSessionManager();
        handler = new VerifyOtpCommandHandler(authService, sessionManager);
    }

    @Test
    void handleReturnsUserRoleInDataPayload() {
        String sessionId = "otp-session-1";
        ConversationSession session = sessionManager.getOrCreate(sessionId);
        session.getContext().put("phoneNumber", "03001234567");

        UUID userId = UUID.randomUUID();
        when(authService.verifyOtp(any(VerifyOtpRequest.class))).thenReturn(
                new AuthResponse("access-tok", "refresh-tok", userId, "Ali", "FARMER", false)
        );

        CommandResult result = handler.handle(Map.of("otp", "1234", "sessionId", sessionId), null);

        assertTrue(result.success());
        assertInstanceOf(Map.class, result.data());
        Map<?, ?> data = (Map<?, ?>) result.data();
        assertEquals("FARMER", data.get("role"));
        assertEquals("access-tok", data.get("accessToken"));
    }

    @Test
    void handleDefaultsBlankRoleToFarmer() {
        String sessionId = "otp-session-2";
        ConversationSession session = sessionManager.getOrCreate(sessionId);
        session.getContext().put("phoneNumber", "03001234567");

        UUID userId = UUID.randomUUID();
        when(authService.verifyOtp(any(VerifyOtpRequest.class))).thenReturn(
                new AuthResponse("access-tok", "refresh-tok", userId, null, null, true)
        );

        CommandResult result = handler.handle(Map.of("otp", "1234", "sessionId", sessionId), null);

        assertTrue(result.success());
        Map<?, ?> data = (Map<?, ?>) result.data();
        assertEquals("FARMER", data.get("role"));
    }
}
