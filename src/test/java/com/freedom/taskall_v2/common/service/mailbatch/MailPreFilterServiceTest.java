package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.freedom.taskall_v2.common.config.MailBatchProperties;

class MailPreFilterServiceTest {

    private final MailBatchProperties properties = new MailBatchProperties();
    private final MailPreFilterService service = new MailPreFilterService(properties);

    @Test
    void excludesMailsWithoutAnyKeyword() {
        FetchedMail withKeyword = new FetchedMail("案件のご紹介", "勤務地は東京です", "a@example.com",
                LocalDateTime.of(2026, 8, 1, 10, 0), List.of());
        FetchedMail withoutKeyword = new FetchedMail("お問い合わせ", "本件について確認します", "b@example.com",
                LocalDateTime.of(2026, 8, 1, 11, 0), List.of());

        List<FetchedMail> result = service.filter(List.of(withoutKeyword, withKeyword));

        assertEquals(1, result.size());
        assertEquals("案件のご紹介", result.get(0).title());
    }

    @Test
    void sortsByReceivedAtAscendingAndTruncatesToMaxMailsPerRun() {
        properties.setMaxMailsPerRun(1);
        FetchedMail older = new FetchedMail("案件A", "単価70万", "a@example.com",
                LocalDateTime.of(2026, 8, 1, 9, 0), List.of());
        FetchedMail newer = new FetchedMail("案件B", "単価80万", "b@example.com",
                LocalDateTime.of(2026, 8, 1, 10, 0), List.of());

        List<FetchedMail> result = service.filter(List.of(newer, older));

        assertEquals(1, result.size());
        assertEquals("案件A", result.get(0).title());
    }
}
