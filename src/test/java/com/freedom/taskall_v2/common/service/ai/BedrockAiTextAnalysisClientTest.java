package com.freedom.taskall_v2.common.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.freedom.taskall_v2.common.config.AiTextAnalysisProperties;

import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

@ExtendWith(MockitoExtension.class)
class BedrockAiTextAnalysisClientTest {

    @Mock
    private BedrockRuntimeClient bedrockRuntimeClient;

    @Test
    void analyzeParsesToolUseResponseIntoAnkenAttributes() {
        AiTextAnalysisProperties properties = new AiTextAnalysisProperties();
        properties.setModelId("anthropic.claude-3-5-sonnet-20241022-v2:0");
        BedrockAiTextAnalysisClient client = new BedrockAiTextAnalysisClient(bedrockRuntimeClient, properties);

        Document toolInput = Document.mapBuilder()
                .putString("category", "ANKEN")
                .putString("ankenName", "金融基幹システム刷新PJT")
                .putString("description", "詳細設計/製造を担当")
                .putString("workPlace", "東京都千代田区")
                .putString("term", "12ヶ月")
                .putString("age", "不問")
                .putString("billingRate", "70万〜90万")
                .putNumber("minRateNum", 70)
                .putNumber("maxRateNum", 90)
                .putNumber("recruitNum", 3)
                .putList("attrNames", List.of(Document.fromString("Java")))
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("extract_mail_attributes").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AiTextAnalysisResult result = client.analyze("【案件】金融基幹システム刷新PJT", "詳細本文", List.of());

        assertEquals(MailCategory.ANKEN, result.getCategory());
        assertEquals("金融基幹システム刷新PJT", result.getAnkenAttributes().get().ankenName());
        assertEquals(70, result.getAnkenAttributes().get().minRateNum());
    }
}
