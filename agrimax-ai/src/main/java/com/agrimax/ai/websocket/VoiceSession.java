package com.agrimax.ai.websocket;

import lombok.Getter;
import lombok.Setter;

import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Getter
public class VoiceSession {
    private final String socketId;
    private final String sessionId;
    private final UUID userId;
    private final String languageHint;
    private final String token;

    @Setter private volatile String role;
    @Setter private volatile VoiceSessionState state = VoiceSessionState.IDLE;
    @Setter private volatile boolean interrupted = false;
    @Setter private volatile boolean processing = false;
    @Setter private volatile boolean continuousMode = false;
    @Setter private volatile long lastAudioChunkAt = System.currentTimeMillis();

    // Multi-turn dialog & financial confirmation state
    @Setter private volatile String pendingIntent;
    private final Map<String, Object> pendingSlots = new ConcurrentHashMap<>();
    @Setter private volatile boolean awaitingConfirmation = false;

    private final CopyOnWriteArrayList<byte[]> audioChunks = new CopyOnWriteArrayList<>();
    private final Object sendLock = new Object();

    public VoiceSession(String socketId, String sessionId, UUID userId, String languageHint, String token) {
        this.socketId = socketId;
        this.sessionId = sessionId;
        this.userId = userId;
        this.languageHint = languageHint;
        this.token = token;
    }

    public void addAudioChunk(byte[] chunk) {
        this.audioChunks.add(chunk);
        this.lastAudioChunkAt = System.currentTimeMillis();
    }

    public byte[] drainAudio() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] chunk : audioChunks) {
            out.writeBytes(chunk);
        }
        audioChunks.clear();
        return out.toByteArray();
    }

    public long currentAudioSize() {
        long total = 0;
        for (byte[] chunk : audioChunks) {
            total += chunk.length;
        }
        return total;
    }

    public void clearPendingDialog() {
        this.pendingIntent = null;
        this.pendingSlots.clear();
        this.awaitingConfirmation = false;
    }
}