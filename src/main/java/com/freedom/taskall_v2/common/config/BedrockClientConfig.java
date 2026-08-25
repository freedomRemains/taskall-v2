package com.freedom.taskall_v2.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

/**
 * AWS SDK for Javaの{@link BedrockRuntimeClient}をBean登録する設定クラスです
 * (メール解析AI、issue #98)。
 *
 * <p>
 * {@code taskall.ai-text-analysis.enabled=true}の場合のみBean登録することで、
 * ローカル開発・単体テスト実行時にAWSリージョン/認証情報が未設定でもアプリ起動やテストの
 * コンテキスト読み込みに支障が出ないようにする({@link KmsClientConfig}と同じ方針)。
 * </p>
 */
@Configuration
@ConditionalOnProperty(prefix = "taskall.ai-text-analysis", name = "enabled", havingValue = "true")
public class BedrockClientConfig {

    /**
     * デフォルトのリージョン・認証情報プロバイダチェーンを使用する{@link BedrockRuntimeClient}を
     * 生成します。本番のEC2インスタンスでは、IAMインスタンスプロファイルの認証情報が
     * 自動的に使用されます。
     */
    @Bean
    public BedrockRuntimeClient bedrockRuntimeClient() {
        // Builder with explicit region to ensure client creation succeeds in test environments.
        // The default credentials provider chain will be used (IAM role in production).
        return BedrockRuntimeClient.builder()
                .region(Region.US_EAST_1)
                .build();
    }
}

