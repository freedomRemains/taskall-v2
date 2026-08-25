package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class AiTextAnalysisPropertiesTest {

    @Test
    void defaultsAreDisabledWithEmptyModelId() {
        AiTextAnalysisProperties properties = new AiTextAnalysisProperties();
        assertFalse(properties.isEnabled());
        assertEquals("", properties.getModelId());
    }

    @Test
    void settersOverrideDefaults() {
        AiTextAnalysisProperties properties = new AiTextAnalysisProperties();
        properties.setEnabled(true);
        properties.setModelId("anthropic.claude-3-5-sonnet-20241022-v2:0");
        assertEquals(true, properties.isEnabled());
        assertEquals("anthropic.claude-3-5-sonnet-20241022-v2:0", properties.getModelId());
    }
}
