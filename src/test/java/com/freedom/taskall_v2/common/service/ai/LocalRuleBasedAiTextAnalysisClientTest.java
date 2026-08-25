package com.freedom.taskall_v2.common.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class LocalRuleBasedAiTextAnalysisClientTest {

    private final LocalRuleBasedAiTextAnalysisClient client = new LocalRuleBasedAiTextAnalysisClient();

    @Test
    void classifiesAsAnkenWhenBodyContainsAnkenKeywords() {
        AiTextAnalysisResult result = client.analyze(
                "【案件】金融基幹システム刷新PJT",
                "案件名: 金融基幹システム刷新PJT\n募集人数: 3名\n単価: 70万〜90万\nJava,Oracle経験者募集",
                List.of());

        assertEquals(MailCategory.ANKEN, result.getCategory());
        assertTrue(result.getAnkenAttributes().isPresent());
        assertEquals("金融基幹システム刷新PJT", result.getAnkenAttributes().get().ankenName());
    }

    @Test
    void classifiesAsJinzaiWhenBodyContainsJinzaiKeywords() {
        AiTextAnalysisResult result = client.analyze(
                "【人材】山田太郎",
                "人材名: 山田太郎\n稼働可能: 即日\nJava,Spring Boot経験あり\n希望単価: 65万",
                List.of());

        assertEquals(MailCategory.JINZAI, result.getCategory());
        assertTrue(result.getJinzaiAttributes().isPresent());
        assertEquals("山田太郎", result.getJinzaiAttributes().get().jinzaiName());
    }

    @Test
    void classifiesAsUnrelatedWhenNoKeywordsMatch() {
        AiTextAnalysisResult result = client.analyze("お問い合わせありがとうございます", "本件について確認いたします。", List.of());

        assertEquals(MailCategory.UNRELATED, result.getCategory());
        assertTrue(result.getAnkenAttributes().isEmpty());
        assertTrue(result.getJinzaiAttributes().isEmpty());
    }

    @Test
    void matchesAlwaysReturnsTrueInLocalImplementation() {
        AnkenAttributes anken = new AnkenAttributes("案件A", "", "", "", "", "", 60, 80, 1, List.of("Java"));
        JinzaiAttributes jinzai = new JinzaiAttributes("人材A", "", "", null, 70, List.of("Java"));

        assertTrue(client.matches(anken, jinzai));
    }
}
