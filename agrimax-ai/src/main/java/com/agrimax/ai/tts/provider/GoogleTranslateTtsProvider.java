package com.agrimax.ai.tts.provider;

import com.agrimax.ai.dto.request.TtsRequest;
import com.agrimax.ai.dto.response.TtsResult;
import com.agrimax.ai.exception.TtsException;
import com.agrimax.ai.tts.TtsProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fallback Text-to-Speech provider using Google Translate public TTS endpoint
 * when commercial TTS credentials (e.g. Azure) are not configured.
 * Produces real spoken MP3 audio for English, Urdu, Sindhi (Arabic script), Hindi, Punjabi, and Pashto.
 */
@Slf4j
@Component
public class GoogleTranslateTtsProvider implements TtsProvider {

    private static final String NAME = "google-free";
    private static final int PRIORITY = 50; // Try after Azure (10)
    private static final int MAX_CHUNK_CHARS = 180;
    private static final Set<String> SUPPORTED_LANGS = Set.of("en", "ur", "sd", "hi", "pa", "ps");

    private final RestClient restClient;
    private final boolean enabled;

    public GoogleTranslateTtsProvider(
            @Value("${agrimax.ai.tts.google-free.enabled:true}") boolean enabled) {
        this.enabled = enabled;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(5000);
        requestFactory.setReadTimeout(8000);

        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36")
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean isAvailable() {
        return enabled;
    }

    @Override
    public boolean supportsLanguage(String language) {
        if (language == null || language.isBlank()) return false;
        return SUPPORTED_LANGS.contains(normalizeLang(language));
    }

    @Override
    public TtsResult synthesize(TtsRequest request) {
        if (!enabled) {
            throw new TtsException("Google Translate TTS fallback is disabled");
        }
        if (request == null || request.text() == null || request.text().isBlank()) {
            throw new TtsException("Cannot synthesize empty text");
        }

        String lang = normalizeLang(request.language());
        String cleanText = request.text()
                .replaceAll("[*_#`~]+", " ")
                .replaceAll("\\s+", " ")
                .trim();

        try {
            byte[] audio = fetchChunks(cleanText, lang);
            if ((audio == null || audio.length == 0) && ("sd".equals(lang) || "pa".equals(lang) || "ps".equals(lang))) {
                // Retry with Urdu script voice which speaks Arabic/Shahmukhi script clearly
                log.debug("[Google TTS] Empty response for '{}', retrying with 'ur'", lang);
                audio = fetchChunks(cleanText, "ur");
                lang = "ur";
            }

            if (audio == null || audio.length == 0) {
                throw new TtsException("Google TTS returned empty audio");
            }

            log.info("[Google TTS] {} chars -> {} bytes | lang={}", cleanText.length(), audio.length, lang);
            return new TtsResult(
                    audio,
                    "audio/mpeg",
                    null,
                    NAME,
                    "google-" + lang
            );
        } catch (TtsException e) {
            throw e;
        } catch (Exception e) {
            throw new TtsException("Google TTS failed: " + e.getMessage(), e);
        }
    }

    private byte[] fetchChunks(String text, String tl) {
        List<String> chunks = chunkText(text, MAX_CHUNK_CHARS);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        for (String chunk : chunks) {
            if (chunk.isBlank()) continue;
            String encoded = URLEncoder.encode(chunk, StandardCharsets.UTF_8);
            String url = "https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=" + tl + "&q=" + encoded;
            try {
                byte[] part = restClient.get()
                        .uri(URI.create(url))
                        .retrieve()
                        .body(byte[].class);
                if (part != null && part.length > 0) {
                    out.write(part);
                }
            } catch (Exception e) {
                if ("sd".equals(tl) || "pa".equals(tl) || "ps".equals(tl)) {
                    log.debug("[Google TTS] Chunk failed for tl={}: {}", tl, e.getMessage());
                    return new byte[0];
                }
                throw new TtsException("Google TTS HTTP error: " + e.getMessage(), e);
            }
        }
        return out.toByteArray();
    }

    private List<String> chunkText(String text, int maxLen) {
        List<String> chunks = new ArrayList<>();
        if (text.length() <= maxLen) {
            chunks.add(text);
            return chunks;
        }
        String[] words = text.split("\\s+");
        StringBuilder current = new StringBuilder();
        for (String w : words) {
            if (current.length() + w.length() + 1 > maxLen) {
                if (!current.isEmpty()) {
                    chunks.add(current.toString().trim());
                    current.setLength(0);
                }
                if (w.length() > maxLen) {
                    chunks.add(w.substring(0, maxLen));
                } else {
                    current.append(w);
                }
            } else {
                if (!current.isEmpty()) current.append(' ');
                current.append(w);
            }
        }
        if (!current.isEmpty()) {
            chunks.add(current.toString().trim());
        }
        return chunks;
    }

    private String normalizeLang(String lang) {
        if (lang == null) return "en";
        String lower = lang.trim().toLowerCase(Locale.ROOT);
        int dash = lower.indexOf('-');
        return dash > 0 ? lower.substring(0, dash) : lower;
    }
}
