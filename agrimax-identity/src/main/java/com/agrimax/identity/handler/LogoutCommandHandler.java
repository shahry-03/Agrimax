package com.agrimax.identity.handler;

import com.agrimax.common.session.ConversationSessionManager;
import com.agrimax.common.voice.CommandHandler;
import com.agrimax.common.voice.CommandResult;
import com.agrimax.common.voice.UIAction;
import com.agrimax.identity.service.RefreshTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * Handles the LOGOUT voice command by revoking active user refresh tokens,
 * clearing the conversation session, and directing the UI to /login.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LogoutCommandHandler implements CommandHandler {

    private final RefreshTokenService refreshTokenService;
    private final ConversationSessionManager sessionManager;

    @Override
    public String supportedIntent() {
        return "LOGOUT";
    }

    @Override
    public CommandResult handle(Map<String, Object> parameters, UUID userId) {
        if (userId == null) {
            return CommandResult.okWithAction(
                    "You are already logged out.",
                    "آپ پہلے ہی لاگ آؤٹ ہیں۔",
                    UIAction.navigate("/login", Map.of("action", "logout")),
                    Map.of("action", "logout", "loggedOut", true, "alreadyLoggedOut", true)
            );
        }

        try {
            refreshTokenService.revokeAllForUser(userId);
        } catch (Exception ex) {
            log.warn("Failed to revoke refresh tokens during voice logout for user {}: {}",
                    userId, ex.getMessage());
        }

        sessionManager.clearSession(userId.toString());

        return CommandResult.okWithAction(
                "You have been logged out successfully. Goodbye!",
                "آپ کو کامیابی سے لاگ آؤٹ کر دیا گیا ہے۔ خدا حافظ!",
                UIAction.navigate("/login", Map.of("action", "logout")),
                Map.of("action", "logout", "loggedOut", true)
        );
    }
}
