package com.freedom.taskall_v2.common.service.mail;

/**
 * メール添付ファイルの保存先(実AWS S3/ローカルMinIO)を抽象化するインタフェースです(issue #98)。
 */
public interface MailAttachmentStorageService {

    /**
     * 添付ファイルの内容をアップロードします。
     *
     * @param objectKey   {@link #buildObjectKey(int, int, String)}で生成したオブジェクトキー
     * @param content     添付ファイルのバイナリ内容
     * @param contentType MIMEタイプ(例: application/pdf)
     */
    void upload(String objectKey, byte[] content, String contentType);

    /**
     * {@code MAIL.ATTACHMENT_PATH}へ保存するオブジェクトキーを生成します。
     * 形式は {@code {yyyyMMdd}/{mailId}_{seq}.{ext}}({@code ext}は{@code fileName}の拡張子)。
     *
     * @param mailId   添付元のMAIL_ID
     * @param sequence 同一メール内での添付ファイル通し番号(1始まり)
     * @param fileName 添付ファイルの元のファイル名(拡張子抽出のみに使用)
     */
    String buildObjectKey(int mailId, int sequence, String fileName);

    /**
     * 保存済みの添付ファイルを削除します。メール保持期間切れ(Task 14の
     * {@code MailRetentionCleanupService})によるMAIL行の物理削除時に、S3上の実体も
     * 削除するために使用します。
     *
     * @param objectKey {@link #buildObjectKey(int, int, String)}で生成したオブジェクトキー
     */
    void delete(String objectKey);
}
