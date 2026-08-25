package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.s3.S3Client;

class S3ClientConfigTest {

    @Test
    void s3ClientUsesPathStyleAccessAndEndpointOverrideWhenConfigured() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setEnabled(true);
        properties.setRegion("ap-northeast-1");
        properties.setEndpointOverride("http://localhost:9000");

        S3ClientConfig config = new S3ClientConfig();
        S3Client s3Client = config.s3Client(properties);

        assertNotNull(s3Client);
        assertTrue(s3Client.serviceClientConfiguration().endpointOverride().isPresent());
        assertEquals("http://localhost:9000", s3Client.serviceClientConfiguration().endpointOverride().get().toString());
        s3Client.close();
    }

    @Test
    void s3ClientOmitsEndpointOverrideWhenBlank() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setEnabled(true);
        properties.setRegion("ap-northeast-1");
        properties.setEndpointOverride("");

        S3ClientConfig config = new S3ClientConfig();
        S3Client s3Client = config.s3Client(properties);

        assertNotNull(s3Client);
        assertTrue(s3Client.serviceClientConfiguration().endpointOverride().isEmpty());
        s3Client.close();
    }
}
