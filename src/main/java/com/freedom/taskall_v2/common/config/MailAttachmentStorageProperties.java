package com.freedom.taskall_v2.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * メール添付ファイルの保存先S3バケット(issue #98)に関する設定を保持するクラスです。
 *
 * <p>
 * 「taskall.mail-attachment-storage」配下の値をバインドします。{@code enabled=false}
 * (デフォルト)の環境では{@link S3ClientConfig}がS3Clientのbeanを生成せず、
 * ローカル開発・単体テスト実行時にAWS認証情報が無くても支障が出ないようにします
 * ({@link MailAddrEncryptionProperties}と同じ方針)。{@code endpointOverride}を
 * 設定した場合はMinIO等S3互換ストレージへのパスススタイルアクセスに切り替えます。
 * </p>
 */
@Component
@ConfigurationProperties(prefix = "taskall.mail-attachment-storage")
public class MailAttachmentStorageProperties {

    /** S3アップロードを有効化するかどうか(デフォルトは無効) */
    private boolean enabled = false;

    /** 添付ファイル保存先バケット名 */
    private String bucketName = "";

    /** S3リージョン */
    private String region = "";

    /** MinIO等S3互換ストレージのエンドポイントURL(実AWS利用時は空文字のまま) */
    private String endpointOverride = "";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBucketName() {
        return bucketName;
    }

    public void setBucketName(String bucketName) {
        this.bucketName = bucketName;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getEndpointOverride() {
        return endpointOverride;
    }

    public void setEndpointOverride(String endpointOverride) {
        this.endpointOverride = endpointOverride;
    }
}
