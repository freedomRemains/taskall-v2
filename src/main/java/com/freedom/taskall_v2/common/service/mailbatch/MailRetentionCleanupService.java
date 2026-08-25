package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * design doc「メール解析とターンアラウンド」節の保持期間ルールを適用するクリーンアップサービスです
 * (issue #98)。バッチ実行の最後に、アカウント単位ではなくDB全体に対して1回だけ実行される。
 *
 * <p>
 * 適用するルールは以下の4点(実行順):
 * </p>
 * <ol>
 * <li>「営業中案件(SALES_ANKEN)」から参照されていないMAIL行を、
 * {@link MailBatchProperties#getUnreferencedMailRetentionDays()}日経過後に添付ファイルごと
 * 物理削除する。</li>
 * <li>{@link MailBatchProperties#getAnkenExpiryDays()}日を経過しても「1:募集中」のANKENは、
 * 強制的に「3:募集終了」へステータス変更する(営業中かどうかに関わらず、募集期限切れの事実は
 * 変わらないため)。</li>
 * <li>「営業中案件」から参照されていないMAIL_MATCHING行を、
 * {@link MailBatchProperties#getMailMatchingRetentionDays()}日経過後に物理削除する。</li>
 * <li>「営業中」であっても、{@link MailBatchProperties#getBlanketRetentionDays()}日経過した
 * MAIL/ANKEN/JINZAI/MAIL_MATCHING/SALES_ANKENは、無条件に物理削除する(削除順は外部キー的な
 * 依存関係の都合上、SALES_ANKEN→MAIL_MATCHING→MAIL→ANKEN→JINZAIの順とする)。</li>
 * </ol>
 */
@Service
public class MailRetentionCleanupService {

    private static final Logger LOGGER = LoggerFactory.getLogger(MailRetentionCleanupService.class);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String FIND_UNREFERENCED_MAIL_SQL = """
            SELECT MAIL_ID, ATTACHMENT_PATH FROM MAIL
            WHERE IS_DELETED = 0 AND CREATED_AT < ?
              AND MAIL_ID NOT IN (SELECT ANKEN_MAIL_ID FROM SALES_ANKEN WHERE IS_DELETED = 0)
              AND MAIL_ID NOT IN (SELECT JINZAI_MAIL_ID FROM SALES_ANKEN WHERE IS_DELETED = 0)
            """;
    private static final String FIND_UNREFERENCED_MAIL_MATCHING_SQL = """
            SELECT MAIL_MATCHING_ID FROM MAIL_MATCHING m
            WHERE m.IS_DELETED = 0 AND m.CREATED_AT < ?
              AND NOT EXISTS (
                  SELECT 1 FROM SALES_ANKEN s
                  WHERE s.IS_DELETED = 0 AND s.ANKEN_MAIL_ID = m.ANKEN_MAIL_ID AND s.JINZAI_MAIL_ID = m.JINZAI_MAIL_ID
              )
            """;
    private static final String FIND_EXPIRED_MAIL_ATTACHMENTS_SQL = """
            SELECT MAIL_ID, ATTACHMENT_PATH FROM MAIL WHERE IS_DELETED = 0 AND CREATED_AT < ?
            """;

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;
    private final MailAttachmentStorageService mailAttachmentStorageService;
    private final MailBatchProperties mailBatchProperties;
    private final MsgUtil msg;

    public MailRetentionCleanupService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate,
            MailAttachmentStorageService mailAttachmentStorageService, MailBatchProperties mailBatchProperties,
            MsgUtil msg) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
        this.mailAttachmentStorageService = mailAttachmentStorageService;
        this.mailBatchProperties = mailBatchProperties;
        this.msg = msg;
    }

    public void cleanup() {
        LocalDateTime now = LocalDateTime.now();

        // 各保持期間ルールを順番に適用
        deleteUnreferencedMail(now.minusDays(mailBatchProperties.getUnreferencedMailRetentionDays()));
        expireOldAnken(now.minusDays(mailBatchProperties.getAnkenExpiryDays()));
        deleteUnreferencedMailMatching(now.minusDays(mailBatchProperties.getMailMatchingRetentionDays()));
        deleteBlanketExpiredRows(now.minusDays(mailBatchProperties.getBlanketRetentionDays()));
    }

    /**
     * 「営業中案件」から参照されていないMAILを、添付ファイルごと削除します。
     */
    private void deleteUnreferencedMail(LocalDateTime threshold) {
        List<LinkedHashMap<String, String>> expiredMails =
                recordQueryService.select(FIND_UNREFERENCED_MAIL_SQL, List.of(threshold.format(DATE_FORMAT)));
        for (LinkedHashMap<String, String> row : expiredMails) {
            deleteMailAttachments(row.get("ATTACHMENT_PATH"));
            jdbcTemplate.update("DELETE FROM MAIL WHERE MAIL_ID = ?", row.get("MAIL_ID"));
        }
    }

    /**
     * 期限切れ(2週間経過)の「1:募集中」ANKENを、強制的に「3:募集終了」へ変更します。
     */
    private void expireOldAnken(LocalDateTime threshold) {
        jdbcTemplate.update("UPDATE ANKEN SET STATUS = 3 WHERE IS_DELETED = 0 AND STATUS = 1 AND CREATED_AT < ?",
                threshold.format(DATE_FORMAT));
    }

    /**
     * 「営業中案件」から参照されていないMAIL_MATCHINGを削除します。
     */
    private void deleteUnreferencedMailMatching(LocalDateTime threshold) {
        List<LinkedHashMap<String, String>> expiredMatchings = recordQueryService
                .select(FIND_UNREFERENCED_MAIL_MATCHING_SQL, List.of(threshold.format(DATE_FORMAT)));
        for (LinkedHashMap<String, String> row : expiredMatchings) {
            jdbcTemplate.update("DELETE FROM MAIL_MATCHING WHERE MAIL_MATCHING_ID = ?", row.get("MAIL_MATCHING_ID"));
        }
    }

    /**
     * 「営業中」であっても2ヶ月(デフォルト60日)を経過したデータは、無条件に物理削除します。
     * SALES_ANKEN→MAIL_MATCHING→MAIL→ATTR_IN_ANKEN→ATTR_IN_JINZAI→ANKEN→JINZAIの順に削除し、
     * 依存関係の逆順削除による整合性崩れを避ける(ATTR_IN_ANKEN/ATTR_IN_JINZAIは、それぞれ
     * ANKEN/JINZAIへの外部キーを持つ属性紐付けテーブルのため、親行削除前に削除しないと
     * 孤立行として残り続けてしまう)。
     */
    private void deleteBlanketExpiredRows(LocalDateTime threshold) {
        String formattedThreshold = threshold.format(DATE_FORMAT);

        // 外部キー依存関係の逆順で削除:
        // SALES_ANKEN → MAIL_MATCHING → MAIL → ATTR_IN_ANKEN → ATTR_IN_JINZAI → ANKEN → JINZAI
        jdbcTemplate.update("DELETE FROM SALES_ANKEN WHERE CREATED_AT < ?", formattedThreshold);
        jdbcTemplate.update("DELETE FROM MAIL_MATCHING WHERE CREATED_AT < ?", formattedThreshold);

        // MAILの添付ファイルを削除してからMAIL行を削除
        List<LinkedHashMap<String, String>> expiredMails =
                recordQueryService.select(FIND_EXPIRED_MAIL_ATTACHMENTS_SQL, List.of(formattedThreshold));
        for (LinkedHashMap<String, String> row : expiredMails) {
            deleteMailAttachments(row.get("ATTACHMENT_PATH"));
        }
        jdbcTemplate.update("DELETE FROM MAIL WHERE CREATED_AT < ?", formattedThreshold);

        // ANKEN/JINZAIの属性紐付け行を、親行の削除前に削除する(孤立行防止)
        jdbcTemplate.update("DELETE FROM ATTR_IN_ANKEN WHERE CREATED_AT < ?", formattedThreshold);
        jdbcTemplate.update("DELETE FROM ATTR_IN_JINZAI WHERE CREATED_AT < ?", formattedThreshold);

        jdbcTemplate.update("DELETE FROM ANKEN WHERE CREATED_AT < ?", formattedThreshold);
        jdbcTemplate.update("DELETE FROM JINZAI WHERE CREATED_AT < ?", formattedThreshold);
    }

    /**
     * カンマ区切りのATTACHMENT_PATHから各オブジェクトキーを削除します。1件の削除失敗で
     * DB行の削除まで止めることは避けるため、失敗時はWARNログのみ出力し処理を継続します。
     */
    private void deleteMailAttachments(String attachmentPath) {
        if (attachmentPath == null || attachmentPath.isBlank()) {
            return;
        }
        for (String objectKey : attachmentPath.split(",")) {
            try {
                mailAttachmentStorageService.delete(objectKey);
            } catch (Exception e) {
                LOGGER.warn(msg.get("msg.warn.common.mailBatch.attachmentDeleteSkipped", objectKey), e);
            }
        }
    }
}
