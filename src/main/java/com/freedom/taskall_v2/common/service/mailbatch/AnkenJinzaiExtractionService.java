package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisResult;
import com.freedom.taskall_v2.common.service.ai.AnkenAttributes;
import com.freedom.taskall_v2.common.service.ai.JinzaiAttributes;
import com.freedom.taskall_v2.common.service.ai.MailCategory;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * 事前フィルタを通過したメールをAIで解析し、案件(ANKEN)/人材(JINZAI)/元メール(MAIL)を
 * DBへ登録するサービスです(issue #98)。
 *
 * <p>
 * design docの方針通り、1回のバッチ実行で新規登録する案件・人材はそれぞれ
 * {@link MailBatchProperties#getMaxAnkenPerRun()}/{@link MailBatchProperties#getMaxJinzaiPerRun()}
 * 件までとし、上限に達した種別は以降スキップする(もう一方の種別がまだ上限未満であれば処理は継続)。
 * 同名の案件/人材が既に存在する場合は重複登録を避けるため取り込まない(design doc
 * 「同じ内容のものが繰り返し送られる傾向」への対応)。
 * </p>
 */
@Service
public class AnkenJinzaiExtractionService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String CREATOR = "mail_batch";

    private static final String FIND_ANKEN_BY_NAME_SQL = """
            SELECT ANKEN_ID FROM ANKEN WHERE ACCNT_ID = ? AND ANKEN_NAME = ? AND IS_DELETED = 0
            """;
    private static final String FIND_JINZAI_BY_NAME_SQL = """
            SELECT JINZAI_ID FROM JINZAI WHERE ACCNT_ID = ? AND JINZAI_NAME = ? AND IS_DELETED = 0
            """;
    private static final String FIND_ATTR_ID_BY_NAME_SQL = """
            SELECT ATTR_ID FROM ATTR WHERE ATTR_NAME = ? AND IS_DELETED = 0
            """;
    private static final String FIND_ANKEN_ID_AFTER_INSERT_SQL = """
            SELECT ANKEN_ID FROM ANKEN WHERE ACCNT_ID = ? AND ANKEN_NAME = ? AND IS_DELETED = 0
            ORDER BY ANKEN_ID DESC
            """;
    private static final String FIND_JINZAI_ID_AFTER_INSERT_SQL = """
            SELECT JINZAI_ID FROM JINZAI WHERE ACCNT_ID = ? AND JINZAI_NAME = ? AND IS_DELETED = 0
            ORDER BY JINZAI_ID DESC
            """;
    private static final String FIND_MAIL_ID_AFTER_INSERT_SQL = """
            SELECT MAIL_ID FROM MAIL WHERE ACCNT_ID = ? AND TITLE = ? AND SENT_BY = ? AND IS_DELETED = 0
            ORDER BY MAIL_ID DESC
            """;

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;
    private final AiTextAnalysisClient aiTextAnalysisClient;
    private final AttachmentTextExtractor attachmentTextExtractor;
    private final MailAttachmentStorageService mailAttachmentStorageService;
    private final MailBatchProperties mailBatchProperties;
    private final MsgUtil msg;

    public AnkenJinzaiExtractionService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate,
            AiTextAnalysisClient aiTextAnalysisClient, AttachmentTextExtractor attachmentTextExtractor,
            MailAttachmentStorageService mailAttachmentStorageService, MailBatchProperties mailBatchProperties,
            MsgUtil msg) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
        this.aiTextAnalysisClient = aiTextAnalysisClient;
        this.attachmentTextExtractor = attachmentTextExtractor;
        this.mailAttachmentStorageService = mailAttachmentStorageService;
        this.mailBatchProperties = mailBatchProperties;
        this.msg = msg;
    }

    public ExtractionResult extract(String accountId, List<FetchedMail> mails) {

        List<ExtractedAnken> ankenList = new ArrayList<>();
        List<ExtractedJinzai> jinzaiList = new ArrayList<>();
        List<InsertedMail> insertedMails = new ArrayList<>();

        // 事前フィルタ通過済みのメールを順次処理
        for (FetchedMail mail : mails) {

            // 上限に達した種別のみスキップし、他方の種別がまだ処理継続可能であれば処理を続ける
            boolean ankenFull = ankenList.size() >= mailBatchProperties.getMaxAnkenPerRun();
            boolean jinzaiFull = jinzaiList.size() >= mailBatchProperties.getMaxJinzaiPerRun();
            if (ankenFull && jinzaiFull) {
                break;
            }

            // 添付ファイルからテキストを抽出し、AIによる解析を実行
            List<String> attachmentTexts = mail.attachments().stream()
                    .map(attachment -> attachmentTextExtractor.extractText(attachment.content(), attachment.fileName()))
                    .toList();
            AiTextAnalysisResult analysisResult = aiTextAnalysisClient.analyze(mail.title(), mail.body(), attachmentTexts);

            // 案件メールの場合
            if (analysisResult.getCategory() == MailCategory.ANKEN && !ankenFull) {
                analysisResult.getAnkenAttributes()
                        .ifPresent(attrs -> tryInsertAnken(accountId, mail, attrs, ankenList, insertedMails));
            }
            // 人材メールの場合
            else if (analysisResult.getCategory() == MailCategory.JINZAI && !jinzaiFull) {
                analysisResult.getJinzaiAttributes()
                        .ifPresent(attrs -> tryInsertJinzai(accountId, mail, attrs, jinzaiList, insertedMails));
            }
            // MailCategory.UNRELATED、および上限到達により処理しなかった種別のメールはMAILへも保存しない
        }

        return new ExtractionResult(ankenList, jinzaiList, insertedMails);
    }

    /**
     * 案件情報を新規登録します。既に同名の案件が登録されている場合は重複登録を避けてスキップします。
     */
    private void tryInsertAnken(String accountId, FetchedMail mail, AnkenAttributes attrs, List<ExtractedAnken> ankenList,
            List<InsertedMail> insertedMails) {

        // 重複チェック(同名の案件が既に存在する場合はスキップ)
        List<LinkedHashMap<String, String>> existing =
                recordQueryService.select(FIND_ANKEN_BY_NAME_SQL, List.of(accountId, attrs.ankenName()));
        if (!existing.isEmpty()) {
            return;
        }

        // ANKENテーブルへ新規登録
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);
        jdbcTemplate.update("""
                INSERT INTO ANKEN
                    (ACCNT_ID, ANKEN_NAME, DESCRIPTION, WORK_PLACE, TERM, AGE, BILLING_RATE, MIN_RATE_NUM,
                     MAX_RATE_NUM, RECRUIT_NUM, STATUS, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY,
                     UPDATED_AT)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 1, 0, ?, ?, ?, ?)
                """, accountId, attrs.ankenName(), attrs.description(), attrs.workPlace(), attrs.term(), attrs.age(),
                attrs.billingRate(), attrs.minRateNum(), attrs.maxRateNum(), attrs.recruitNum(), CREATOR, currentDate,
                CREATOR, currentDate);

        // 登録したANKEN_IDを再取得
        String ankenId = reloadSingleId(FIND_ANKEN_ID_AFTER_INSERT_SQL, List.of(accountId, attrs.ankenName()),
                "ANKEN_ID", "msg.err.common.mailBatch.ankenRowReloadFailed", accountId, attrs.ankenName());

        // ATTR_IN_ANKENテーブルへ属性紐づけを登録
        insertAttrLinks("ATTR_IN_ANKEN", "ANKEN_ID", ankenId, attrs.attrNames());

        // MAILテーブルへ元メールを登録
        String mailId = insertMail(accountId, mail);

        // 結果リストへ追加
        ankenList.add(new ExtractedAnken(ankenId, mailId, attrs.attrNames()));
        insertedMails.add(new InsertedMail(mailId, mail.title(), mail.body()));
    }

    /**
     * 人材情報を新規登録します。既に同名の人材が登録されている場合は重複登録を避けてスキップします。
     */
    private void tryInsertJinzai(String accountId, FetchedMail mail, JinzaiAttributes attrs,
            List<ExtractedJinzai> jinzaiList, List<InsertedMail> insertedMails) {

        // 重複チェック(同名の人材が既に存在する場合はスキップ)
        List<LinkedHashMap<String, String>> existing =
                recordQueryService.select(FIND_JINZAI_BY_NAME_SQL, List.of(accountId, attrs.jinzaiName()));
        if (!existing.isEmpty()) {
            return;
        }

        // JINZAIテーブルへ新規登録
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);
        jdbcTemplate.update("""
                INSERT INTO JINZAI
                    (ACCNT_ID, JINZAI_NAME, DESCRIPTION, STATION, AGE, BILLING_RATE, STATUS, VERSION, IS_DELETED,
                     CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)
                VALUES (?, ?, ?, ?, ?, ?, 1, 1, 0, ?, ?, ?, ?)
                """, accountId, attrs.jinzaiName(), attrs.description(), attrs.station(), attrs.age(),
                attrs.billingRate(), CREATOR, currentDate, CREATOR, currentDate);

        // 登録したJINZAI_IDを再取得
        String jinzaiId = reloadSingleId(FIND_JINZAI_ID_AFTER_INSERT_SQL, List.of(accountId, attrs.jinzaiName()),
                "JINZAI_ID", "msg.err.common.mailBatch.jinzaiRowReloadFailed", accountId, attrs.jinzaiName());

        // ATTR_IN_JINZAIテーブルへ属性紐づけを登録
        insertAttrLinks("ATTR_IN_JINZAI", "JINZAI_ID", jinzaiId, attrs.attrNames());

        // MAILテーブルへ元メールを登録
        String mailId = insertMail(accountId, mail);

        // 結果リストへ追加
        jinzaiList.add(new ExtractedJinzai(jinzaiId, mailId, attrs.attrNames()));
        insertedMails.add(new InsertedMail(mailId, mail.title(), mail.body()));
    }

    /**
     * ATTRマスタに存在する属性名のみ、案件/人材内属性の紐づけ行を登録します。マスタに無い属性名は
     * WARNログのみ出力しスキップします(AIの抽出精度に起因する未知の属性値でバッチを止めないため)。
     */
    private void insertAttrLinks(String linkTableName, String ownerIdColumn, String ownerId, List<String> attrNames) {
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);

        // 各属性名について、ATTRマスタに存在する場合のみ紐づけを登録
        for (String attrName : attrNames) {
            List<LinkedHashMap<String, String>> attrRows =
                    recordQueryService.select(FIND_ATTR_ID_BY_NAME_SQL, List.of(attrName));
            if (attrRows.isEmpty()) {
                // ATTRマスタに存在しない属性名はWARNログのみ出力してスキップ
                org.slf4j.LoggerFactory.getLogger(AnkenJinzaiExtractionService.class)
                        .warn(msg.get("msg.warn.common.mailBatch.attrNotFound", attrName));
                continue;
            }

            // 属性紐づけテーブルへINSERT
            String attrId = attrRows.get(0).get("ATTR_ID");
            jdbcTemplate.update(String.format("""
                    INSERT INTO %s (%s, ATTR_ID, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)
                    VALUES (?, ?, 1, 0, ?, ?, ?, ?)
                    """, linkTableName, ownerIdColumn), ownerId, attrId, CREATOR, currentDate, CREATOR, currentDate);
        }
    }

    /**
     * 案件/人材/元メール、いずれのメールでも検知した場合はMAILテーブルへ元メールを保存します。
     * 添付ファイルはS3へアップロードし、オブジェクトキーをカンマ区切りでATTACHMENT_PATHへ保存します。
     */
    private String insertMail(String accountId, FetchedMail mail) {
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);

        // MAILテーブルへINSERT(ATTACHMENT_PATHは後から更新)
        jdbcTemplate.update("""
                INSERT INTO MAIL
                    (ACCNT_ID, SENT_BY, TITLE, HONBUN, ATTACHMENT_PATH, VERSION, IS_DELETED, CREATED_BY, CREATED_AT,
                     UPDATED_BY, UPDATED_AT)
                VALUES (?, ?, ?, ?, '', 1, 0, ?, ?, ?, ?)
                """, accountId, mail.fromAddress(), mail.title(), truncateBody(mail.body()), CREATOR, currentDate,
                CREATOR, currentDate);

        // 登録したMAIL_IDを再取得
        String mailId = reloadSingleId(FIND_MAIL_ID_AFTER_INSERT_SQL, List.of(accountId, mail.title(), mail.fromAddress()),
                "MAIL_ID", "msg.err.common.mailBatch.mailRowReloadFailed", accountId, mail.title());

        // 添付ファイルがある場合はS3へアップロードし、ATTACHMENT_PATHを更新
        if (!mail.attachments().isEmpty()) {
            String attachmentPath = uploadAttachments(mailId, mail);
            jdbcTemplate.update("UPDATE MAIL SET ATTACHMENT_PATH = ? WHERE MAIL_ID = ?", attachmentPath, mailId);
        }

        return mailId;
    }

    /**
     * 添付ファイルをS3へアップロードし、オブジェクトキーのカンマ区切り文字列を返します。
     */
    private String uploadAttachments(String mailId, FetchedMail mail) {
        List<String> objectKeys = new ArrayList<>();
        int sequence = 1;

        // 各添付ファイルをS3へアップロード
        for (var attachment : mail.attachments()) {
            String objectKey = mailAttachmentStorageService.buildObjectKey(Integer.parseInt(mailId), sequence,
                    attachment.fileName());
            mailAttachmentStorageService.upload(objectKey, attachment.content(), guessContentType(attachment.fileName()));
            objectKeys.add(objectKey);
            sequence++;
        }

        return String.join(",", objectKeys);
    }

    /**
     * ファイル名からContent-Typeを推測します(主要な添付ファイル形式のみ対応)。
     */
    private String guessContentType(String fileName) {
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".pdf")) {
            return "application/pdf";
        }
        if (lowerName.endsWith(".docx")) {
            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        }
        if (lowerName.endsWith(".xlsx")) {
            return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        }
        return "application/octet-stream";
    }

    /**
     * MAIL.HONBUNはVARCHAR(4096)のため、超過分は切り捨てて取り込む(design doc「メール」テーブル
     * 定義の「レングスまでで切り捨てて取り込み」方針に準拠)。
     */
    private String truncateBody(String body) {
        return body.length() > 4096 ? body.substring(0, 4096) : body;
    }

    /**
     * INSERT直後の行をSELECTで再取得し、主キーの値を返します。再取得に失敗した場合は
     * ApplicationInternalExceptionをスローします。
     */
    private String reloadSingleId(String sql, List<String> params, String idColumn, String errorMessageKey,
            String... errorMessageArgs) {
        List<LinkedHashMap<String, String>> rows = recordQueryService.select(sql, params);
        if (rows.isEmpty()) {
            throw new ApplicationInternalException(msg.get(errorMessageKey, (Object[]) errorMessageArgs));
        }
        return rows.get(0).get(idColumn);
    }
}
