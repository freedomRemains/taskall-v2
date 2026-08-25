package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.service.ai.AnkenAttributes;
import com.freedom.taskall_v2.common.service.ai.JinzaiAttributes;
import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * 検出済みの案件・人材を総当たりでマッチングし、{@code MAIL_MATCHING}へ登録するサービスです
 * (issue #98)。design docの方針通り、いきなり全ペアをAIに渡すのではなく、まずJava側で単金
 * レンジ・属性(スキル等)の単純な一致による足切りを行い、通過したペアのみAIの最終判定へ渡す。
 */
@Service
public class AnkenJinzaiMatchingService {

    private static final Logger LOGGER = LoggerFactory.getLogger(AnkenJinzaiMatchingService.class);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String CREATOR = "mail_batch";

    private static final String FIND_ANKEN_SQL = """
            SELECT ANKEN_ID, ANKEN_NAME, DESCRIPTION, WORK_PLACE, TERM, AGE, BILLING_RATE, MIN_RATE_NUM, MAX_RATE_NUM,
                   RECRUIT_NUM
            FROM ANKEN WHERE ANKEN_ID = ?
            """;
    private static final String FIND_JINZAI_SQL = """
            SELECT JINZAI_ID, JINZAI_NAME, DESCRIPTION, STATION, AGE, BILLING_RATE
            FROM JINZAI WHERE JINZAI_ID = ?
            """;
    private static final String FIND_EXISTING_MATCHING_SQL = """
            SELECT MAIL_MATCHING_ID FROM MAIL_MATCHING
            WHERE ANKEN_MAIL_ID = ? AND JINZAI_MAIL_ID = ? AND IS_DELETED = 0
            """;

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;
    private final AiTextAnalysisClient aiTextAnalysisClient;
    private final MsgUtil msg;

    public AnkenJinzaiMatchingService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate,
            AiTextAnalysisClient aiTextAnalysisClient, MsgUtil msg) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
        this.aiTextAnalysisClient = aiTextAnalysisClient;
        this.msg = msg;
    }

    /**
     * 案件と人材のマッチングを実行します。各ペアについて足切り判定とAI判定を行い、
     * 両方を通過したペアをMAIL_MATCHINGテーブルに登録します。
     */
    public void match(List<ExtractedAnken> ankenList, List<ExtractedJinzai> jinzaiList) {
        // 全案件×全人材の総当たりでマッチング判定を行う
        for (ExtractedAnken anken : ankenList) {
            AnkenAttributes ankenAttributes = loadAnkenAttributes(anken.ankenId());
            for (ExtractedJinzai jinzai : jinzaiList) {
                JinzaiAttributes jinzaiAttributes = loadJinzaiAttributes(jinzai.jinzaiId());

                // 足切り判定: 単金レンジ・属性による簡易マッチング
                if (!passesFootcut(ankenAttributes, jinzaiAttributes)) {
                    continue;
                }
                // AI判定: 足切りを通過したペアのみAIに最終判断を依頼
                if (!judgeMatch(anken, jinzai, ankenAttributes, jinzaiAttributes)) {
                    continue;
                }
                // マッチング成立: MAIL_MATCHINGテーブルに登録(既存レコードがある場合はスキップ)
                insertMailMatchingIfAbsent(anken.mailId(), jinzai.mailId());
            }
        }
    }

    /**
     * 単金レンジ(案件のMIN_RATE_NUM〜MAX_RATE_NUMに人材の希望単金が収まるか)と、スキル等の
     * 属性(1件以上共通する属性があるか)による足切りです。値が未設定(null/空)の場合は、
     * その観点での足切りをスキップして通過させる(AI抽出精度のばらつきで過剰に除外しないため)。
     */
    private boolean passesFootcut(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes) {
        // 単金レンジチェック: 案件のmin/max、人材の希望単金がすべて設定されている場合のみ判定
        if (ankenAttributes.minRateNum() != null && ankenAttributes.maxRateNum() != null
                && jinzaiAttributes.billingRate() != null) {
            if (jinzaiAttributes.billingRate() < ankenAttributes.minRateNum()
                    || jinzaiAttributes.billingRate() > ankenAttributes.maxRateNum()) {
                return false;
            }
        }
        // 属性チェック: 案件・人材双方に属性が設定されている場合のみ判定
        if (!ankenAttributes.attrNames().isEmpty() && !jinzaiAttributes.attrNames().isEmpty()) {
            return ankenAttributes.attrNames().stream().anyMatch(jinzaiAttributes.attrNames()::contains);
        }
        return true;
    }

    /**
     * AIによるマッチング判定を実行します。AI呼び出しに失敗した場合は、このペアを
     * 不一致として扱い、バッチ処理全体は継続します。
     */
    private boolean judgeMatch(ExtractedAnken anken, ExtractedJinzai jinzai, AnkenAttributes ankenAttributes,
            JinzaiAttributes jinzaiAttributes) {
        try {
            return aiTextAnalysisClient.matches(ankenAttributes, jinzaiAttributes);
        } catch (Exception e) {
            // AI呼び出し自体の技術的失敗はバッチを止めず、このペアを不一致として扱って処理を継続する
            LOGGER.warn(msg.get("msg.warn.common.mailBatch.aiMatchJudgmentFailed", anken.ankenId(), jinzai.jinzaiId()), e);
            return false;
        }
    }

    /**
     * MAIL_MATCHINGテーブルに新規レコードを挿入します。既にレコードが存在する場合は
     * スキップします(同一ペアの重複登録を防ぐため)。
     */
    private void insertMailMatchingIfAbsent(String ankenMailId, String jinzaiMailId) {
        // 既存レコードチェック: 同じペアのMAIL_MATCHINGレコードが既に存在するか確認
        ArrayList<LinkedHashMap<String, String>> existing =
                recordQueryService.select(FIND_EXISTING_MATCHING_SQL, List.of(ankenMailId, jinzaiMailId));
        if (!existing.isEmpty()) {
            return;
        }
        // 新規挿入: 現在日時を共通カラムに設定してMAIL_MATCHINGに登録
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);
        jdbcTemplate.update("""
                INSERT INTO MAIL_MATCHING
                    (ANKEN_MAIL_ID, JINZAI_MAIL_ID, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)
                VALUES (?, ?, 1, 0, ?, ?, ?, ?)
                """, ankenMailId, jinzaiMailId, CREATOR, currentDate, CREATOR, currentDate);
    }

    /**
     * 案件IDから案件属性を取得します。ANKENテーブル本体とATTR_IN_ANKENテーブルから
     * 属性リストを読み込みます。
     */
    private AnkenAttributes loadAnkenAttributes(String ankenId) {
        // ANKEN本体の情報を取得
        ArrayList<LinkedHashMap<String, String>> rows = recordQueryService.select(FIND_ANKEN_SQL, List.of(ankenId));
        LinkedHashMap<String, String> row = rows.get(0);
        // ATTR_IN_ANKENから属性名リストを取得
        List<String> attrNames = loadAttrNames("ATTR_IN_ANKEN", "ANKEN_ID", ankenId);
        return new AnkenAttributes(row.get("ANKEN_NAME"), row.get("DESCRIPTION"), row.get("WORK_PLACE"),
                row.get("TERM"), row.get("AGE"), row.get("BILLING_RATE"), parseIntOrNull(row.get("MIN_RATE_NUM")),
                parseIntOrNull(row.get("MAX_RATE_NUM")), parseIntOrNull(row.get("RECRUIT_NUM")),
                attrNames);
    }

    /**
     * 人材IDから人材属性を取得します。JINZAIテーブル本体とATTR_IN_JINZAIテーブルから
     * 属性リストを読み込みます。
     */
    private JinzaiAttributes loadJinzaiAttributes(String jinzaiId) {
        // JINZAI本体の情報を取得
        ArrayList<LinkedHashMap<String, String>> rows = recordQueryService.select(FIND_JINZAI_SQL, List.of(jinzaiId));
        LinkedHashMap<String, String> row = rows.get(0);
        // ATTR_IN_JINZAIから属性名リストを取得
        List<String> attrNames = loadAttrNames("ATTR_IN_JINZAI", "JINZAI_ID", jinzaiId);
        return new JinzaiAttributes(row.get("JINZAI_NAME"), row.get("DESCRIPTION"), row.get("STATION"),
                parseIntOrNull(row.get("AGE")), parseIntOrNull(row.get("BILLING_RATE")),
                attrNames);
    }

    /**
     * 指定されたリンクテーブルから属性名リストを取得します。
     */
    private List<String> loadAttrNames(String linkTableName, String ownerIdColumn, String ownerId) {
        String sql = String.format("""
                SELECT a.ATTR_NAME AS ATTR_NAME
                FROM %s l JOIN ATTR a ON l.ATTR_ID = a.ATTR_ID
                WHERE l.%s = ? AND l.IS_DELETED = 0
                """, linkTableName, ownerIdColumn);
        return recordQueryService.select(sql, List.of(ownerId)).stream().map(row -> row.get("ATTR_NAME")).toList();
    }

    /**
     * 文字列をInteger型にパースします。null/空白の場合はnullを返します。
     */
    private Integer parseIntOrNull(String value) {
        return (value == null || value.isBlank()) ? null : Integer.parseInt(value);
    }
}
