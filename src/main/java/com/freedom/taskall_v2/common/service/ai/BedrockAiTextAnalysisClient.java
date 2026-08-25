package com.freedom.taskall_v2.common.service.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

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
import software.amazon.awssdk.services.bedrockruntime.model.Tool;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

/**
 * AWS Bedrock(Converse API + Tool Use)を用いてメール本文・添付ファイルのテキストから
 * 案件/人材情報を抽出する本番用の{@link AiTextAnalysisClient}実装クラスです(issue #98)。
 *
 * <p>
 * モデルの自然文回答をパースする代わりに、Tool Use(Function Calling)で構造化データを
 * 直接取得することで、パース失敗によるバッチ全体の異常終了リスクを避ける。
 * {@code taskall.ai-text-analysis.enabled=true}の環境でのみ有効化される
 * ({@link com.freedom.taskall_v2.common.config.BedrockClientConfig}参照)。
 * </p>
 */
@Service
@ConditionalOnProperty(prefix = "taskall.ai-text-analysis", name = "enabled", havingValue = "true")
public class BedrockAiTextAnalysisClient implements AiTextAnalysisClient {

    private static final String TOOL_NAME = "extract_mail_attributes";

    private final BedrockRuntimeClient bedrockRuntimeClient;
    private final AiTextAnalysisProperties properties;
    private final MsgUtil msgUtil;

    public BedrockAiTextAnalysisClient(BedrockRuntimeClient bedrockRuntimeClient, AiTextAnalysisProperties properties,
            MsgUtil msgUtil) {
        this.bedrockRuntimeClient = bedrockRuntimeClient;
        this.properties = properties;
        this.msgUtil = msgUtil;
    }

    @Override
    public AiTextAnalysisResult analyze(String mailTitle, String mailBody, List<String> attachmentTexts) {

        // メール件名・本文・添付ファイルのテキストを1つのユーザーメッセージにまとめてモデルへ渡す
        String combinedText = "件名: " + mailTitle + "\n本文: " + mailBody + "\n添付ファイル内容: "
                + String.join("\n", attachmentTexts);

        // Converse APIを使ってBedrockモデルを呼び出し、Tool Useレスポンスを取得する
        ConverseResponse response;
        try {
            response = bedrockRuntimeClient.converse(request -> request
                    .modelId(properties.getModelId())
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromText(
                                    "以下のメールが「案件情報」「人材情報」「どちらでもない」のいずれかを判定し、"
                                            + TOOL_NAME + "ツールを呼び出して結果を返してください。\n" + combinedText))
                            .build())
                    .toolConfig(ToolConfiguration.builder()
                            .tools(Tool.builder()
                                    .toolSpec(ToolSpecification.builder()
                                            .name(TOOL_NAME)
                                            .inputSchema(ToolInputSchema.builder()
                                                    .json(Document.mapBuilder().build())
                                                    .build())
                                            .build())
                                    .build())
                            .build()));
        } catch (SdkException e) {
            throw new ApplicationInternalException(msgUtil.get("msg.err.common.mailBatch.bedrockApiCallFailed"), e);
        }

        // レスポンスからToolUseBlockを抽出し、構造化データとして解析する
        Optional<ToolUseBlock> toolUseBlock = response.output().message().content().stream()
                .filter(cb -> cb.type() == ContentBlock.Type.TOOL_USE)
                .map(ContentBlock::toolUse)
                .findFirst();

        if (toolUseBlock.isEmpty()) {
            return AiTextAnalysisResult.unrelated();
        }

        try {
            Document input = toolUseBlock.get().input();
            String category = input.asMap().get("category").asString();

            return switch (category) {
                case "ANKEN" -> AiTextAnalysisResult.forAnken(toAnkenAttributes(input));
                case "JINZAI" -> AiTextAnalysisResult.forJinzai(toJinzaiAttributes(input));
                default -> AiTextAnalysisResult.unrelated();
            };
        } catch (RuntimeException e) {
            throw new ApplicationInternalException(msgUtil.get("msg.err.common.mailBatch.bedrockResponseParsingFailed"), e);
        }
    }

    /**
     * Tool UseレスポンスのDocument構造から{@link AnkenAttributes}へ変換します。
     * パース失敗時はランタイム例外を外側のtry-catchで捕捉する前提。
     */
    private AnkenAttributes toAnkenAttributes(Document input) {
        var map = input.asMap();
        return new AnkenAttributes(
                map.get("ankenName").asString(),
                map.get("description").asString(),
                map.get("workPlace").asString(),
                map.get("term").asString(),
                map.get("age").asString(),
                map.get("billingRate").asString(),
                map.get("minRateNum").asNumber().intValue(),
                map.get("maxRateNum").asNumber().intValue(),
                map.get("recruitNum").asNumber().intValue(),
                toAttrNames(map.get("attrNames")));
    }

    /**
     * Tool UseレスポンスのDocument構造から{@link JinzaiAttributes}へ変換します。
     * パース失敗時はランタイム例外を外側のtry-catchで捕捉する前提。
     */
    private JinzaiAttributes toJinzaiAttributes(Document input) {
        var map = input.asMap();
        return new JinzaiAttributes(
                map.get("jinzaiName").asString(),
                map.get("description").asString(),
                map.get("station").asString(),
                map.containsKey("age") ? map.get("age").asNumber().intValue() : null,
                map.containsKey("billingRate") ? map.get("billingRate").asNumber().intValue() : null,
                toAttrNames(map.get("attrNames")));
    }

    /**
     * attrNamesのDocument配列をString配列へ変換します。
     * パース失敗時はランタイム例外を外側のtry-catchで捕捉する前提。
     */
    private List<String> toAttrNames(Document attrNamesDocument) {
        if (attrNamesDocument == null) {
            return List.of();
        }
        List<String> attrNames = new ArrayList<>();
        for (Document attrName : attrNamesDocument.asList()) {
            attrNames.add(attrName.asString());
        }
        return attrNames;
    }

    /**
     * 足切り(Task 13)を通過した案件・人材のペアについて、Converse APIへ両者の属性を渡し、
     * 「マッチしているか(true/false)」のツール呼び出し結果を最終判断として採用します。
     */
    @Override
    public boolean matches(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes) {
        String prompt = "以下の案件と人材がマッチしているか判定し、match_mail_pairツールを呼び出して" + "結果を返してください。\n"
                + "案件: " + ankenAttributes.ankenName() + " / " + ankenAttributes.description() + " / 単価"
                + ankenAttributes.minRateNum() + "万〜" + ankenAttributes.maxRateNum() + "万 / スキル"
                + ankenAttributes.attrNames() + "\n" + "人材: " + jinzaiAttributes.jinzaiName() + " / "
                + jinzaiAttributes.description() + " / 希望単価" + jinzaiAttributes.billingRate() + "万 / スキル"
                + jinzaiAttributes.attrNames();

        // Converse APIを使ってマッチング判定を行うToolUseリクエストを送信する
        ConverseResponse response;
        try {
            response = bedrockRuntimeClient.converse(request -> request
                    .modelId(properties.getModelId())
                    .messages(Message.builder().role(ConversationRole.USER).content(ContentBlock.fromText(prompt)).build())
                    .toolConfig(ToolConfiguration.builder()
                            .tools(Tool.builder()
                                    .toolSpec(ToolSpecification.builder()
                                            .name("match_mail_pair")
                                            .inputSchema(ToolInputSchema.builder().json(Document.mapBuilder().build()).build())
                                            .build())
                                    .build())
                            .build()));
        } catch (SdkException e) {
            throw new ApplicationInternalException(msgUtil.get("msg.err.common.mailBatch.bedrockApiCallFailed"), e);
        }

        // レスポンスからToolUseBlockを抽出し、isMatchフィールドの値を返す
        try {
            return response.output().message().content().stream()
                    .filter(cb -> cb.type() == ContentBlock.Type.TOOL_USE)
                    .map(ContentBlock::toolUse)
                    .findFirst()
                    .map(toolUseBlock -> toolUseBlock.input().asMap().get("isMatch").asBoolean())
                    .orElse(false);
        } catch (RuntimeException e) {
            throw new ApplicationInternalException(msgUtil.get("msg.err.common.mailBatch.bedrockResponseParsingFailed"), e);
        }
    }
}
