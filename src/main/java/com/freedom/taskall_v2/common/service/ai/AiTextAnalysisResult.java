package com.freedom.taskall_v2.common.service.ai;

import java.util.Optional;

/**
 * AI解析結果(issue #98)。{@code category}が{@link MailCategory#ANKEN}の場合のみ
 * {@link #ankenAttributes}が、{@link MailCategory#JINZAI}の場合のみ{@link #jinzaiAttributes}が
 * 値を持つ。
 */
public final class AiTextAnalysisResult {

    private final MailCategory category;
    private final AnkenAttributes ankenAttributes;
    private final JinzaiAttributes jinzaiAttributes;

    private AiTextAnalysisResult(MailCategory category, AnkenAttributes ankenAttributes,
            JinzaiAttributes jinzaiAttributes) {
        this.category = category;
        this.ankenAttributes = ankenAttributes;
        this.jinzaiAttributes = jinzaiAttributes;
    }

    public static AiTextAnalysisResult forAnken(AnkenAttributes ankenAttributes) {
        return new AiTextAnalysisResult(MailCategory.ANKEN, ankenAttributes, null);
    }

    public static AiTextAnalysisResult forJinzai(JinzaiAttributes jinzaiAttributes) {
        return new AiTextAnalysisResult(MailCategory.JINZAI, null, jinzaiAttributes);
    }

    public static AiTextAnalysisResult unrelated() {
        return new AiTextAnalysisResult(MailCategory.UNRELATED, null, null);
    }

    public MailCategory getCategory() {
        return category;
    }

    public Optional<AnkenAttributes> getAnkenAttributes() {
        return Optional.ofNullable(ankenAttributes);
    }

    public Optional<JinzaiAttributes> getJinzaiAttributes() {
        return Optional.ofNullable(jinzaiAttributes);
    }
}
