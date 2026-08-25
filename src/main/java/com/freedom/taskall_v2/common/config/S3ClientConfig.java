package com.freedom.taskall_v2.common.config;

import java.net.URI;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * AWS SDK for Javaの{@link S3Client}をBean登録する設定クラスです(メール添付ファイル保存、issue #98)。
 *
 * <p>
 * {@code taskall.mail-attachment-storage.enabled=true}の場合のみBean登録することで、
 * ローカル開発・単体テスト実行時にAWSリージョン/認証情報が未設定でもアプリ起動やテストの
 * コンテキスト読み込みに支障が出ないようにする({@link KmsClientConfig}と同じ方針)。
 * ローカル環境では{@code endpointOverride}(MinIOのURL)を設定することで、実AWSではなく
 * MinIOへパススタイルアクセスする(バケット名をパスの一部として扱う。実AWSはバーチャル
 * ホスト形式が既定だがMinIOはパススタイル形式のみに対応するため、両者を切り替える)。
 * </p>
 */
@Configuration
@ConditionalOnProperty(prefix = "taskall.mail-attachment-storage", name = "enabled", havingValue = "true")
public class S3ClientConfig {

    /**
     * {@code endpointOverride}が設定されている場合はMinIO等のS3互換ストレージへ、
     * 未設定の場合は実AWS S3へ接続する{@link S3Client}を生成します。
     */
    @Bean
    public S3Client s3Client(MailAttachmentStorageProperties properties) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(properties.getRegion()))
                .forcePathStyle(true);

        if (!properties.getEndpointOverride().isBlank()) {
            builder.endpointOverride(URI.create(properties.getEndpointOverride()));
        }

        return builder.build();
    }
}
