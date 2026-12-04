package com.agrimax.identity.handler;

import com.agrimax.common.session.ConversationSessionManager;
import com.agrimax.common.voice.CommandResult;
import com.agrimax.common.voice.UIAction;
import com.agrimax.identity.service.RefreshTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LogoutCommandHandlerTest {

    private RefreshTokenService refreshTokenService;
    private ConversationSessionManager sessionManager;
    private LogoutCommandHandler handler;

    @BeforeEach
    void setUp() {
        refreshTokenService = mock(RefreshTokenService.class);
        sessionManager = mock(ConversationSessionManager.class);
        handler = new LogoutCommandHandler(refreshTokenService, sessionManager);
    }

    @Test
    void supportedIntentIsLogout() {
        assertEquals("LOGOUT", handler.supportedIntent());
    }

    @Test
    void handleAuthenticatedUserRevokesTokensClearsSessionAndNavigatesToLogin() {
        UUID userId = UUID.randomUUID();

        CommandResult result = handler.handle(Map.of(), userId);

        verify(refreshTokenService).revokeAllForUser(userId);
        verify(sessionManager).clearSession(userId.toString());

        assertTrue(result.success());
        assertNotNull(result.uiAction());
        assertEquals(UIAction.ActionType.NAVIGATE, result.uiAction().type());
        assertEquals("/login", result.uiAction().target());
        assertEquals("logout", result.uiAction().params().get("action"));

        assertInstanceOf(Map.class, result.data());
        Map<?, ?> data = (Map<?, ?>) result.data();
        assertEquals(Boolean.TRUE, data.get("loggedOut"));
        assertEquals("logout", data.get("action"));
    }

    @Test
    void handleUnauthenticatedUserReturnsFriendlyMessageWithoutAskingForPhone() {
        CommandResult result = handler.handle(Map.of(), null);

        verifyNoInteractions(refreshTokenService);
        verifyNoInteractions(sessionManager);

        assertTrue(result.success());
        assertTrue(result.messageEn().toLowerCase().contains("already logged out"));
        assertFalse(result.messageEn().toLowerCase().contains("phone"));
        assertEquals(UIAction.ActionType.NAVIGATE, result.uiAction().type());
        assertEquals("/login", result.uiAction().target());

        assertInstanceOf(Map.class, result.data());
        Map<?, ?> data = (Map<?, ?>) result.data();
        assertEquals(Boolean.TRUE, data.get("loggedOut"));
        assertEquals(Boolean.TRUE, data.get("alreadyLoggedOut"));
    }

    @Test
    void handleRevokeFailureStillClearsSessionAndSucceeds() {
        UUID userId = UUID.randomUUID();
        doThrow(new RuntimeException("DB error")).when(refreshTokenService).revokeAllForUser(userId);

        CommandResult result = handler.handle(Map.of(), userId);

        verify(sessionManager).clearSession(userId.toString());
        assertTrue(result.success());
        assertEquals("/login", result.uiAction().target());
    }
}
