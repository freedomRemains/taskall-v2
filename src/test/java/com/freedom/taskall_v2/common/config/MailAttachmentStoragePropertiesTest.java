package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class MailAttachmentStoragePropertiesTest {

    @Test
    void defaultsAreDisabledWithEmptyValues() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        assertFalse(properties.isEnabled());
        assertEquals("", properties.getBucketName());
        assertEquals("", properties.getRegion());
        assertEquals("", properties.getEndpointOverride());
    }

    @Test
    void settersOverrideDefaults() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setEnabled(true);
        properties.setBucketName("taskallv2-mail-123456789012");
        properties.setRegion("ap-northeast-1");
        properties.setEndpointOverride("http://localhost:9000");
        assertEquals(true, properties.isEnabled());
        assertEquals("taskallv2-mail-123456789012", properties.getBucketName());
        assertEquals("ap-northeast-1", properties.getRegion());
        assertEquals("http://localhost:9000", properties.getEndpointOverride());
    }
}
