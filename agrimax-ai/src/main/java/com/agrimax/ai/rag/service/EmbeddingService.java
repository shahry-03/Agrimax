package com.agrimax.ai.rag.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates dense text embeddings via Gemini Embedding API with automatic
 * deterministic local feature-hashing fallback so RAG never fails offline or on rate limits.
 */
@Slf4j
@Service
public class EmbeddingService {

    public static final String LOCAL_MODEL = "local-tfidf-hash-v1";
    private static final int LOCAL_DIM = 256;
    private static final int MAX_INPUT_CHARS = 8000;
    private static final Duration ERROR_COOLDOWN = Duration.ofMinutes(2);
    private static final Duration NOT_FOUND_COOLDOWN = Duration.ofMinutes(30);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String embeddingModel;
    private final boolean geminiEnabled;
    private volatile Instant cooldownUntil = null;

    public record EmbeddingVector(double[] values, String model) {}

    @Autowired
    public EmbeddingService(
            @Value("${agrimax.ai.gemini.api-key:}") String apiKey,
            @Value("${agrimax.ai.gemini.base-url:https://generativelanguage.googleapis.com/v1beta}") String baseUrl,
            @Value("${agrimax.ai.rag.embedding-model:gemini-embedding-001}") String embeddingModel,
            @Value("${agrimax.ai.gemini.enabled:true}") boolean geminiEnabled,
            ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.embeddingModel = embeddingModel;
        this.geminiEnabled = geminiEnabled && apiKey != null && !apiKey.isBlank();
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("x-goog-api-key", apiKey != null ? apiKey : "")
                .build();
    }

    public String getConfiguredModel() {
        return geminiEnabled ? embeddingModel : LOCAL_MODEL;
    }

    public EmbeddingVector embed(String text) {
        if (text == null || text.isBlank()) {
            return new EmbeddingVector(new double[LOCAL_DIM], LOCAL_MODEL);
        }

        String trimmed = text.length() > MAX_INPUT_CHARS ? text.substring(0, MAX_INPUT_CHARS) : text;

        if (geminiEnabled && !isInCooldown()) {
            try {
                Map<String, Object> body = Map.of(
                        "model", "models/" + embeddingModel,
                        "content", Map.of("parts", List.of(Map.of("text", trimmed)))
                );

                String responseJson = restClient.post()
                        .uri("/models/{model}:embedContent", embeddingModel)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(String.class);

                JsonNode valuesNode = objectMapper.readTree(responseJson).at("/embedding/values");
                if (valuesNode.isArray() && !valuesNode.isEmpty()) {
                    double[] vec = new double[valuesNode.size()];
                    for (int i = 0; i < valuesNode.size(); i++) {
                        vec[i] = valuesNode.get(i).asDouble();
                    }
                    normalizeL2(vec);
                    return new EmbeddingVector(vec, embeddingModel);
                }
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "";
                boolean notFound = msg.contains("404") || msg.contains("NOT_FOUND");
                cooldownUntil = Instant.now().plus(notFound ? NOT_FOUND_COOLDOWN : ERROR_COOLDOWN);
                log.warn("[RAG-Embed] Gemini embedding unavailable ({}), falling back to local vector", msg);
            }
        }

        return localHashEmbed(trimmed);
    }

    public EmbeddingVector localHashEmbed(String text) {
        double[] vec = new double[LOCAL_DIM];
        List<String> tokens = tokenize(text);
        if (tokens.isEmpty()) {
            return new EmbeddingVector(vec, LOCAL_MODEL);
        }

        for (String tok : tokens) {
            int bucket = Math.floorMod(tok.hashCode(), LOCAL_DIM);
            double sign = ((tok.hashCode() >>> 16) & 1) == 0 ? 1.0 : -1.0;
            vec[bucket] += sign;
        }
        for (int i = 0; i < tokens.size() - 1; i++) {
            String bigram = tokens.get(i) + "_" + tokens.get(i + 1);
            int bucket = Math.floorMod(bigram.hashCode(), LOCAL_DIM);
            double sign = ((bigram.hashCode() >>> 16) & 1) == 0 ? 1.0 : -1.0;
            vec[bucket] += 0.7 * sign;
        }

        normalizeL2(vec);
        return new EmbeddingVector(vec, LOCAL_MODEL);
    }

    public static double cosineSimilarity(double[] a, double[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom > 1e-12 ? dot / denom : 0.0;
    }

    public String toJson(double[] vector) {
        try {
            return objectMapper.writeValueAsString(vector);
        } catch (Exception e) {
            return "[]";
        }
    }

    public double[] fromJson(String json) {
        if (json == null || json.isBlank()) return new double[0];
        try {
            return objectMapper.readValue(json, double[].class);
        } catch (Exception e) {
            return new double[0];
        }
    }

    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) return List.of();
        String lower = text.toLowerCase(Locale.ROOT);
        String[] raw = lower.split("[^\\p{L}\\p{Nd}]+");
        List<String> out = new ArrayList<>(raw.length);
        for (String t : raw) {
            if (t.length() >= 2) {
                out.add(t);
            }
        }
        return out;
    }

    private boolean isInCooldown() {
        Instant until = cooldownUntil;
        if (until == null) return false;
        if (Instant.now().isAfter(until)) {
            cooldownUntil = null;
            return false;
        }
        return true;
    }

    private static void normalizeL2(double[] vec) {
        double sum = 0.0;
        for (double v : vec) {
            sum += v * v;
        }
        double norm = Math.sqrt(sum);
        if (norm > 1e-12) {
            for (int i = 0; i < vec.length; i++) {
                vec[i] /= norm;
            }
        }
    }
}
