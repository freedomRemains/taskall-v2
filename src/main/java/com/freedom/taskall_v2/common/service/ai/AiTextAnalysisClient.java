package com.freedom.taskall_v2.common.service.ai;

import java.util.List;

/**
 * メール本文・添付ファイルのテキストから、案件/人材情報を抽出するAI解析クライアントの
 * インタフェースです(issue #98)。ローカル環境では{@link LocalRuleBasedAiTextAnalysisClient}
 * (キーワードマッチングの簡易実装)、本番環境ではBedrockAiTextAnalysisClient(Task 7)が使用されます。
 */
public interface AiTextAnalysisClient {

    /**
     * メールの件名・本文・添付ファイルのテキストから、案件/人材情報を抽出します。
     *
     * @param mailTitle       メール件名
     * @param mailBody        メール本文
     * @param attachmentTexts 添付ファイルから抽出したテキスト(Task 8参照。添付が無い場合は空リスト)
     */
    AiTextAnalysisResult analyze(String mailTitle, String mailBody, List<String> attachmentTexts);

    /**
     * 足切り(Task 13の単純な属性一致チェック)を通過した案件・人材のペアについて、実際に
     * マッチしている(営業を検討する価値がある)かどうかをAIに最終判断させます。
     *
     * @param ankenAttributes  案件の属性(DBのANKEN/ATTR_IN_ANKENから再構成したもの)
     * @param jinzaiAttributes 人材の属性(DBのJINZAI/ATTR_IN_JINZAIから再構成したもの)
     */
    boolean matches(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes);
}
