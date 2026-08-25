package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.db.RecordQueryService;

/**
 * design doc記載の「メール件名の先頭・本文末尾の「【】」囲みの元メールID」を検知し、
 * {@code MAIL.RELATED_MAIL_ID}へ紐づけるサービスです(issue #98)。
 *
 * <p>
 * 「稼働状況確認」「人材提案」メールとその返信メールの追跡に使用される仕組みだが、この
 * マーカー検知・紐づけ自体は解析バッチが取り込んだ全てのメールに対して汎用的に行う。
 * マーカー内のIDが実際に存在する(削除されていない)MAIL行を指している場合のみ更新する。
 * </p>
 */
@Service
public class RelatedMailLinkService {

    private static final Pattern MAIL_ID_MARKER_PATTERN = Pattern.compile("【(\\d+)】");

    private static final String FIND_MAIL_BY_ID_SQL = "SELECT MAIL_ID FROM MAIL WHERE MAIL_ID = ? AND IS_DELETED = 0";

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;

    public RelatedMailLinkService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 新規登録されたメールリストの各メールについて、件名または本文に「【数字】」マーカーが
     * 含まれているかを検査し、マーカー内のIDが既存MAIL行を指している場合は
     * {@code MAIL.RELATED_MAIL_ID}へ紐づけを行います。
     */
    public void linkRelatedMails(List<InsertedMail> insertedMails) {
        // 各メールについて関連メールIDを抽出・存在確認・紐づけ更新を行う
        for (InsertedMail mail : insertedMails) {
            extractRelatedMailId(mail).ifPresent(relatedMailId -> {
                if (!relatedMailId.equals(mail.mailId()) && existsMail(relatedMailId)) {
                    jdbcTemplate.update("UPDATE MAIL SET RELATED_MAIL_ID = ? WHERE MAIL_ID = ?", relatedMailId,
                            mail.mailId());
                }
            });
        }
    }

    /**
     * 件名または本文から「【数字】」マーカーを検出し、最初に見つかったIDを返します。
     * マーカーが見つからない場合は{@code Optional.empty()}を返します。
     */
    private java.util.Optional<String> extractRelatedMailId(InsertedMail mail) {
        // 件名から検索
        Matcher titleMatcher = MAIL_ID_MARKER_PATTERN.matcher(mail.title());
        if (titleMatcher.find()) {
            return java.util.Optional.of(titleMatcher.group(1));
        }
        // 本文から検索
        Matcher bodyMatcher = MAIL_ID_MARKER_PATTERN.matcher(mail.body());
        if (bodyMatcher.find()) {
            return java.util.Optional.of(bodyMatcher.group(1));
        }
        return java.util.Optional.empty();
    }

    /**
     * 指定されたMAIL_IDが削除されていない状態でDBに存在するかを確認します。
     */
    private boolean existsMail(String mailId) {
        return !recordQueryService.select(FIND_MAIL_BY_ID_SQL, List.of(mailId)).isEmpty();
    }
}
