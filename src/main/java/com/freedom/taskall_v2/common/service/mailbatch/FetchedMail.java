package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.util.List;

/**
 * IMAPで取得したメール1件分のデータです(issue #98)。
 */
public record FetchedMail(String title, String body, String fromAddress, LocalDateTime receivedAt,
        List<FetchedAttachment> attachments) {
}
