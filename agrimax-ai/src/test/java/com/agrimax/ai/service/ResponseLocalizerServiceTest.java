package com.agrimax.ai.service;

import com.agrimax.ai.llm.HybridLlmService;
import com.agrimax.common.voice.CommandResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResponseLocalizerServiceTest {

    private HybridLlmService llm;
    private ResponseLocalizerService localizer;

    @BeforeEach
    void setUp() {
        llm = mock(HybridLlmService.class);
        localizer = new ResponseLocalizerService(llm, new LanguageDetector());
    }

    @Test
    void returnsEnglishDirectlyWithoutLlm() {
        CommandResult result = CommandResult.ok("Wheat price is Rs 4200 per 40kg.", "گندم کی قیمت 4200 روپے فی 40 کلو ہے۔");
        String out = localizer.localize(result, "en");
        assertEquals("Wheat price is Rs 4200 per 40kg.", out);
        verifyNoInteractions(llm);
    }

    @Test
    void returnsUrduDirectlyWithoutLlm() {
        CommandResult result = CommandResult.ok("Wheat price is Rs 4200 per 40kg.", "گندم کی قیمت 4200 روپے فی 40 کلو ہے۔");
        String out = localizer.localize(result, "ur");
        assertEquals("گندم کی قیمت 4200 روپے فی 40 کلو ہے۔", out);
        verifyNoInteractions(llm);
    }

    @Test
    void translatesAndCachesSindhiViaLlm() {
        when(llm.chat(anyString(), contains("Wheat price"), anyDouble(), anyInt()))
                .thenReturn("ڪڻڪ جو اگهه 4200 رپيا في 40 ڪلو آهي.");

        CommandResult result = CommandResult.ok("Wheat price is Rs 4200.", "گندم کی قیمت 4200 روپے ہے۔");
        String first = localizer.localize(result, "sd");
        String second = localizer.localize(result, "sindhi");

        assertEquals("ڪڻڪ جو اگهه 4200 رپيا في 40 ڪلو آهي.", first);
        assertEquals(first, second);
        verify(llm, times(1)).chat(anyString(), anyString(), anyDouble(), anyInt());
    }

    @Test
    void usesPreLocalizedDataWhenProvided() {
        CommandResult result = CommandResult.ok(
                "Advice in English",
                "اردو مشورہ",
                Map.of("messageLocalized", "سنڌي مشورو")
        );
        String out = localizer.localize(result, "sd");
        assertEquals("سنڌي مشورو", out);
        verifyNoInteractions(llm);
    }
}
