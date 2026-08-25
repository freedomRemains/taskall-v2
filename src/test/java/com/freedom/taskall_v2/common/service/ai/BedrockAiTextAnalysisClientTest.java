package com.freedom.taskall_v2.common.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.freedom.taskall_v2.common.config.AiTextAnalysisProperties;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.util.MsgUtil;

import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.exception.SdkException;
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

    @Mock
    private MsgUtil msgUtil;

    private BedrockAiTextAnalysisClient client;
    private AiTextAnalysisProperties properties;

    @BeforeEach
    void setUp() {
        properties = new AiTextAnalysisProperties();
        properties.setModelId("anthropic.claude-3-5-sonnet-20241022-v2:0");
        client = new BedrockAiTextAnalysisClient(bedrockRuntimeClient, properties, msgUtil);
        
        // Mock MsgUtil responses (lenient to avoid UnnecessaryStubbingException)
        lenient().when(msgUtil.get("msg.err.common.mailBatch.bedrockResponseParsingFailed"))
                .thenReturn("Bedrockレスポンスの解析に失敗しました。");
        lenient().when(msgUtil.get("msg.err.common.mailBatch.bedrockApiCallFailed"))
                .thenReturn("Bedrock APIの呼び出しに失敗しました。");
    }

    @Test
    void analyzeParsesToolUseResponseIntoAnkenAttributes() {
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

    @Test
    void analyzeParsesToolUseResponseIntoJinzaiAttributes() {
        Document toolInput = Document.mapBuilder()
                .putString("category", "JINZAI")
                .putString("jinzaiName", "山田太郎")
                .putString("description", "Java/Spring開発経験5年")
                .putString("station", "東京駅")
                .putNumber("age", 30)
                .putNumber("billingRate", 80)
                .putList("attrNames", List.of(Document.fromString("Java"), Document.fromString("Spring")))
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("extract_mail_attributes").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AiTextAnalysisResult result = client.analyze("【人材】山田太郎", "詳細本文", List.of());

        assertEquals(MailCategory.JINZAI, result.getCategory());
        assertEquals("山田太郎", result.getJinzaiAttributes().get().jinzaiName());
        assertEquals(30, result.getJinzaiAttributes().get().age());
        assertEquals(80, result.getJinzaiAttributes().get().billingRate());
    }

    @Test
    void analyzeReturnsUnrelatedWhenNoToolUseBlock() {
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromText("テキストレスポンス"))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AiTextAnalysisResult result = client.analyze("無関係なメール", "詳細本文", List.of());

        assertEquals(MailCategory.UNRELATED, result.getCategory());
    }

    @Test
    void analyzeReturnsUnrelatedWhenCategoryIsUnknown() {
        Document toolInput = Document.mapBuilder()
                .putString("category", "OTHER")
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("extract_mail_attributes").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AiTextAnalysisResult result = client.analyze("無関係なメール", "詳細本文", List.of());

        assertEquals(MailCategory.UNRELATED, result.getCategory());
    }

    @Test
    void analyzeThrowsApplicationInternalExceptionWhenResponseParsingFails() {
        Document toolInput = Document.mapBuilder()
                .putString("category", "ANKEN")
                // minRateNumフィールドが欠落している
                .putString("ankenName", "テスト案件")
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("extract_mail_attributes").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        ApplicationInternalException exception = assertThrows(ApplicationInternalException.class,
                () -> client.analyze("【案件】テスト", "詳細本文", List.of()));

        assertEquals("Bedrockレスポンスの解析に失敗しました。", exception.getMessage());
    }

    @Test
    void analyzeThrowsApplicationInternalExceptionWhenBedrockApiCallFails() {
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class)))
                .thenThrow(SdkException.builder().message("Throttling").build());

        ApplicationInternalException exception = assertThrows(ApplicationInternalException.class,
                () -> client.analyze("テスト件名", "詳細本文", List.of()));

        assertEquals("Bedrock APIの呼び出しに失敗しました。", exception.getMessage());
    }

    @Test
    void matchesReturnsTrue() {
        Document toolInput = Document.mapBuilder()
                .putBoolean("isMatch", true)
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("match_mail_pair").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AnkenAttributes anken = new AnkenAttributes("案件A", "説明", "東京", "6ヶ月", "不問", "60万〜80万", 60, 80, 2, List.of("Java"));
        JinzaiAttributes jinzai = new JinzaiAttributes("人材B", "説明", "東京駅", 30, 70, List.of("Java"));

        boolean result = client.matches(anken, jinzai);

        assertTrue(result);
    }

    @Test
    void matchesReturnsFalse() {
        Document toolInput = Document.mapBuilder()
                .putBoolean("isMatch", false)
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("match_mail_pair").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AnkenAttributes anken = new AnkenAttributes("案件A", "説明", "東京", "6ヶ月", "不問", "60万〜80万", 60, 80, 2, List.of("Java"));
        JinzaiAttributes jinzai = new JinzaiAttributes("人材B", "説明", "東京駅", 30, 120, List.of("Python"));

        boolean result = client.matches(anken, jinzai);

        assertFalse(result);
    }

    @Test
    void matchesReturnsFalseWhenNoToolUseBlock() {
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromText("テキストレスポンス"))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AnkenAttributes anken = new AnkenAttributes("案件A", "説明", "東京", "6ヶ月", "不問", "60万〜80万", 60, 80, 2, List.of("Java"));
        JinzaiAttributes jinzai = new JinzaiAttributes("人材B", "説明", "東京駅", 30, 70, List.of("Java"));

        boolean result = client.matches(anken, jinzai);

        assertFalse(result);
    }

    @Test
    void matchesThrowsApplicationInternalExceptionWhenResponseParsingFails() {
        Document toolInput = Document.mapBuilder()
                // isMatchフィールドが欠落している
                .putString("dummy", "value")
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("match_mail_pair").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AnkenAttributes anken = new AnkenAttributes("案件A", "説明", "東京", "6ヶ月", "不問", "60万〜80万", 60, 80, 2, List.of("Java"));
        JinzaiAttributes jinzai = new JinzaiAttributes("人材B", "説明", "東京駅", 30, 70, List.of("Java"));

        ApplicationInternalException exception = assertThrows(ApplicationInternalException.class,
                () -> client.matches(anken, jinzai));

        assertEquals("Bedrockレスポンスの解析に失敗しました。", exception.getMessage());
    }

    @Test
    void matchesThrowsApplicationInternalExceptionWhenBedrockApiCallFails() {
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class)))
                .thenThrow(SdkException.builder().message("Model not found").build());

        AnkenAttributes anken = new AnkenAttributes("案件A", "説明", "東京", "6ヶ月", "不問", "60万〜80万", 60, 80, 2, List.of("Java"));
        JinzaiAttributes jinzai = new JinzaiAttributes("人材B", "説明", "東京駅", 30, 70, List.of("Java"));

        ApplicationInternalException exception = assertThrows(ApplicationInternalException.class,
                () -> client.matches(anken, jinzai));

        assertEquals("Bedrock APIの呼び出しに失敗しました。", exception.getMessage());
    }
}
