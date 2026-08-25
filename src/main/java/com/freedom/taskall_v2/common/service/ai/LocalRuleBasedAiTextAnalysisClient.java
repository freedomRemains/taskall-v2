package com.freedom.taskall_v2.common.service.ai;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * ローカル開発・単体テスト環境向けの{@link AiTextAnalysisClient}実装クラスです(issue #98)。
 *
 * <p>
 * {@code taskall.ai-text-analysis.enabled=false}(デフォルト)の環境で使用されます。
 * 実際のAI(AWS Bedrock)は呼び出さず、件名・本文中のキーワード有無・「ラベル: 値」形式の
 * 行を正規表現で抽出するだけの簡易判定を行う。<b>実際の文章読解は一切行わないため、
 * 本番相当の抽出精度は提供しません。</b>本番環境では必ず
 * {@code taskall.ai-text-analysis.enabled=true}を設定し、{@code BedrockAiTextAnalysisClient}
 * を使用してください。
 * </p>
 */
@Service
@ConditionalOnProperty(prefix = "taskall.ai-text-analysis", name = "enabled", havingValue = "false",
        matchIfMissing = true)
public class LocalRuleBasedAiTextAnalysisClient implements AiTextAnalysisClient {

    private static final List<String> ANKEN_KEYWORDS = List.of("案件", "募集人数", "PJT", "常駐");
    private static final List<String> JINZAI_KEYWORDS = List.of("人材", "稼働可能", "希望単価", "経験あり");

    private static final Pattern ANKEN_NAME_PATTERN = Pattern.compile("案件名[:：]\\s*(.+)");
    private static final Pattern JINZAI_NAME_PATTERN = Pattern.compile("人材名[:：]\\s*(.+)");

    @Override
    public AiTextAnalysisResult analyze(String mailTitle, String mailBody, List<String> attachmentTexts) {

        // 添付ファイルのテキストも判定対象に含めるため、件名・本文・全添付テキストを結合してから
        // キーワードの有無を判定する(design doc「メール解析AIの実現案」の判定順序に準拠)。
        String combinedText = mailTitle + "\n" + mailBody + "\n" + String.join("\n", attachmentTexts);

        boolean matchesAnken = containsAny(combinedText, ANKEN_KEYWORDS);
        boolean matchesJinzai = containsAny(combinedText, JINZAI_KEYWORDS);

        if (matchesAnken) {
            return AiTextAnalysisResult.forAnken(extractAnkenAttributes(mailTitle, mailBody));
        }
        if (matchesJinzai) {
            return AiTextAnalysisResult.forJinzai(extractJinzaiAttributes(mailTitle, mailBody));
        }
        return AiTextAnalysisResult.unrelated();
    }

    private boolean containsAny(String text, List<String> keywords) {
        return keywords.stream().anyMatch(text::contains);
    }

    /**
     * 「案件名: xxx」形式の行を正規表現で抽出し、無ければ件名をそのまま案件名として使用する
     * (ローカル簡易実装のため、他の属性は本文全体をDESCRIPTIONとして流用する程度に留める)。
     */
    private AnkenAttributes extractAnkenAttributes(String mailTitle, String mailBody) {
        Matcher matcher = ANKEN_NAME_PATTERN.matcher(mailBody);
        String ankenName = matcher.find() ? matcher.group(1).trim() : mailTitle;
        return new AnkenAttributes(ankenName, mailBody, "", "", "", "", null, null, null, List.of());
    }

    /**
     * 「人材名: xxx」形式の行を正規表現で抽出し、無ければ件名をそのまま人材名として使用する。
     */
    private JinzaiAttributes extractJinzaiAttributes(String mailTitle, String mailBody) {
        Matcher matcher = JINZAI_NAME_PATTERN.matcher(mailBody);
        String jinzaiName = matcher.find() ? matcher.group(1).trim() : mailTitle;
        return new JinzaiAttributes(jinzaiName, mailBody, "", null, null, List.of());
    }

    /**
     * ローカル簡易実装では、単金レンジ・属性の一致判定は既に呼び出し元(Task 13の足切り)で
     * 行われている前提のため、常にマッチするものとして扱う(本番のAI判定はBedrockAiTextAnalysisClient
     * が担う)。
     */
    @Override
    public boolean matches(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes) {
        return true;
    }
}
