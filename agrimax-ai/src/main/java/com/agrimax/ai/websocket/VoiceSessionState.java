package com.agrimax.ai.websocket;

public enum VoiceSessionState {
    IDLE,
    LISTENING,
    CONTINUOUS_LISTENING,
    PROCESSING,
    SPEAKING,
    AWAITING_CONFIRMATION,
    ENDED
}