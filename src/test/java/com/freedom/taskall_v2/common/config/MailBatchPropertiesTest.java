package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
    }

    @Test
    void settersOverrideDefaults() {
        MailBatchProperties properties = new MailBatchProperties();
        properties.setCronExpression("0 0 4 * * *");
        properties.setUnreferencedMailRetentionDays(5);
        properties.setAnkenExpiryDays(20);
        properties.setMailMatchingRetentionDays(21);
        properties.setBlanketRetentionDays(90);
        assertEquals("0 0 4 * * *", properties.getCronExpression());
        assertEquals(5, properties.getUnreferencedMailRetentionDays());
        assertEquals(20, properties.getAnkenExpiryDays());
        assertEquals(21, properties.getMailMatchingRetentionDays());
        assertEquals(90, properties.getBlanketRetentionDays());
    }
}
