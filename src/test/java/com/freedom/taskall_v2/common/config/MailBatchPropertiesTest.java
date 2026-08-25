package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

class MailBatchPropertiesTest {

    @Test
    void defaultsMatchDesignSpec() {
        MailBatchProperties properties = new MailBatchProperties();
        assertEquals("0 0 3 * * *", properties.getCronExpression());
        assertEquals(3, properties.getUnreferencedMailRetentionDays());
        assertEquals(14, properties.getAnkenExpiryDays());
        assertEquals(14, properties.getMailMatchingRetentionDays());
        assertEquals(60, properties.getBlanketRetentionDays());
        assertEquals(50, properties.getMaxMailsPerRun());
        assertEquals(10, properties.getMaxAnkenPerRun());
        assertEquals(10, properties.getMaxJinzaiPerRun());
        assertEquals(List.of("単価", "勤務地", "スキル", "最寄り駅"), properties.getPreFilterKeywords());
    }

    @Test
    void settersOverrideDefaults() {
        MailBatchProperties properties = new MailBatchProperties();
        properties.setCronExpression("0 0 4 * * *");
        properties.setUnreferencedMailRetentionDays(5);
        properties.setAnkenExpiryDays(20);
        properties.setMailMatchingRetentionDays(21);
        properties.setBlanketRetentionDays(90);
        properties.setMaxMailsPerRun(100);
        properties.setMaxAnkenPerRun(20);
        properties.setMaxJinzaiPerRun(20);
        properties.setPreFilterKeywords(List.of("単価"));
        assertEquals("0 0 4 * * *", properties.getCronExpression());
        assertEquals(5, properties.getUnreferencedMailRetentionDays());
        assertEquals(20, properties.getAnkenExpiryDays());
        assertEquals(21, properties.getMailMatchingRetentionDays());
        assertEquals(90, properties.getBlanketRetentionDays());
        assertEquals(100, properties.getMaxMailsPerRun());
        assertEquals(20, properties.getMaxAnkenPerRun());
        assertEquals(20, properties.getMaxJinzaiPerRun());
        assertEquals(List.of("単価"), properties.getPreFilterKeywords());
    }
}
