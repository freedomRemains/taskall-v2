package com.freedom.taskall_v2.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * メール本文・添付ファイルのAI解析(issue #98、AWS Bedrock)に関する設定を保持するクラスです。
 *
 * <p>
 * 「taskall.ai-text-analysis」配下の値をバインドします。{@code enabled=false}(デフォルト)の
 * 環境では{@code LocalRuleBasedAiTextAnalysisClient}(キーワードマッチングによる簡易判定)が
 * 使用され、{@code enabled=true}の本番環境では{@code BedrockAiTextAnalysisClient}が
 * 使用されます({@link MailAddrEncryptionProperties}のKMS/Local切替と同じ方針)。
 * </p>
 */
@Component
@ConfigurationProperties(prefix = "taskall.ai-text-analysis")
public class AiTextAnalysisProperties {

    /** Bedrockによる解析を有効化するかどうか(デフォルトは無効、ローカルルールベース実装を使用) */
    private boolean enabled = false;

    /** 使用するBedrockモデルID */
    private String modelId = "";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getModelId() {
        return modelId;
    }

    public void setModelId(String modelId) {
        this.modelId = modelId;
    }
}
