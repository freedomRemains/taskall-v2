package com.freedom.taskall_v2.common.service.mailbatch;

/**
 * IMAPで取得したメールの添付ファイル1件分のデータです(issue #98)。
 */
public record FetchedAttachment(String fileName, byte[] content) {
}
