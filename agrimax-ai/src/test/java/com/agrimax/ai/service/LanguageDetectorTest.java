package com.agrimax.ai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LanguageDetectorTest {

    private LanguageDetector detector;

    @BeforeEach
    void setUp() {
        detector = new LanguageDetector();
    }

    @Test
    void detectsEnglishCorrectly() {
        var result = detector.detect("Tell me the price of wheat today");
        assertEquals("en", result.language());
        assertTrue(result.isEnglish());
        assertTrue(result.confidence() >= 0.75);
    }

    @Test
    void detectsUrduScriptCorrectly() {
        var result = detector.detect("آج گندم کی قیمت بتاؤ");
        assertEquals("ur", result.language());
        assertTrue(result.isUrdu());
        assertTrue(result.confidence() >= 0.85);
    }

    @Test
    void detectsRomanUrduCorrectly() {
        var result = detector.detect("gehu ki keemat kya hai");
        assertEquals("ur", result.language());
        assertTrue(result.isUrdu());
    }

    @Test
    void detectsSindhiScriptCorrectly() {
        var result = detector.detect("ڪڻڪ جو اگهه ٻڌايو");
        assertEquals("sd", result.language());
        assertTrue(result.isSindhi());
        assertEquals("sindhi-script", result.reason());
    }

    @Test
    void detectsRomanSindhiCorrectly() {
        var result = detector.detect("kanak jo bhaau chha aahe");
        assertEquals("sd", result.language());
        assertTrue(result.isSindhi());
    }

    @Test
    void resolvesEffectiveLanguageCombiningWhisperAndText() {
        // Explicit Sindhi script wins even if Whisper reported Urdu
        var sindhiText = detector.detect("ڪڻڪ جو اگهه ٻڌايو");
        assertEquals("sd", detector.resolveEffectiveLanguage("urdu", sindhiText));

        // Whisper Sindhi wins for ambiguous short text
        var englishLike = detector.detect("wheat");
        assertEquals("sd", detector.resolveEffectiveLanguage("sindhi", englishLike));

        // Strong English text overrides accidental Whisper Urdu
        var englishStrong = detector.detect("What is the price of wheat in the market");
        assertEquals("en", detector.resolveEffectiveLanguage("ur", englishStrong));

        // Unknown Whisper falls back to detected text language
        assertEquals("ur", detector.resolveEffectiveLanguage("unknown", detector.detect("گندم کی قیمت")));

        // Unsupported Whisper hallucinations (e.g., "ta" Tamil on short Urdu) fall back to text language
        assertEquals("ur", detector.resolveEffectiveLanguage("ta", detector.detect("aap ko kamyabi se log out kar diya gaya hai")));
    }
}
