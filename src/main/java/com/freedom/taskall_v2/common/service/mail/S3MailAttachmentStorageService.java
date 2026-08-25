package com.freedom.taskall_v2.common.service.mail;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailAttachmentStorageProperties;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.util.MsgUtil;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * AWS SDK for Javaの{@link S3Client}を用いてメール添付ファイルをアップロードする実装クラスです
 * (issue #98)。ローカル環境ではMinIOへ、本番環境では実AWS S3へ、{@link S3Client}の
 * エンドポイント設定(Task 3の{@code S3ClientConfig}参照)によって透過的に切り替わります。
 */
@Service
public class S3MailAttachmentStorageService implements MailAttachmentStorageService {

    private static final DateTimeFormatter DATE_DIR_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final S3Client s3Client;
    private final MailAttachmentStorageProperties properties;
    private final MsgUtil msg;
    private final Clock clock;

    @Autowired
    public S3MailAttachmentStorageService(S3Client s3Client, MailAttachmentStorageProperties properties, MsgUtil msg) {
        this(s3Client, properties, msg, Clock.systemDefaultZone());
    }

    S3MailAttachmentStorageService(S3Client s3Client, MailAttachmentStorageProperties properties, MsgUtil msg,
            Clock clock) {
        this.s3Client = s3Client;
        this.properties = properties;
        this.msg = msg;
        this.clock = clock;
    }

    @Override
    public void upload(String objectKey, byte[] content, String contentType) {
        // S3へのPutObject要求を構築する。バケット名・オブジェクトキー・ContentTypeを指定する。
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(objectKey)
                .contentType(contentType)
                .build();
        try {
            // S3Clientを用いてオブジェクトをアップロードする。
            s3Client.putObject(request, RequestBody.fromBytes(content));
        } catch (SdkException e) {
            // S3 SDK例外が発生した場合、システム内部エラーとしてラップする。
            throw new ApplicationInternalException(
                    msg.get("msg.err.common.mailBatch.attachmentUploadFailed", objectKey), e);
        }
    }

    @Override
    public String buildObjectKey(int mailId, int sequence, String fileName) {
        // 現在日付を"yyyyMMdd"形式でディレクトリパスとする。
        String dateDir = LocalDate.now(clock).format(DATE_DIR_FORMAT);
        // ファイル名から拡張子を抽出する。
        String extension = extractExtension(fileName);
        // "{yyyyMMdd}/{mailId}_{seq}.{ext}"形式でオブジェクトキーを構築する。
        return dateDir + "/" + mailId + "_" + sequence + (extension.isEmpty() ? "" : "." + extension);
    }

    @Override
    public void delete(String objectKey) {
        try {
            // S3Clientを用いてオブジェクトを削除する。
            s3Client.deleteObject(builder -> builder.bucket(properties.getBucketName()).key(objectKey));
        } catch (SdkException e) {
            // S3 SDK例外が発生した場合、システム内部エラーとしてラップする。
            throw new ApplicationInternalException(
                    msg.get("msg.err.common.mailBatch.attachmentDeleteFailed", objectKey), e);
        }
    }

    /**
     * ファイル名から拡張子(ドット除く)を抽出します。拡張子が無い場合は空文字を返します。
     */
    private String extractExtension(String fileName) {
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dotIndex + 1);
    }
}
