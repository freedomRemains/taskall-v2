package com.freedom.taskall_v2.common.service.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.freedom.taskall_v2.common.config.MailAttachmentStorageProperties;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.util.MsgUtil;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@ExtendWith(MockitoExtension.class)
class S3MailAttachmentStorageServiceTest {

    @Mock
    private S3Client s3Client;

    private MsgUtil msg;

    @BeforeEach
    void setUp() {
        msg = new MsgUtil();
    }

    @Test
    void buildObjectKeyFormatsAsYyyyMmDdMailIdSequenceExtension() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC);
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, new MailAttachmentStorageProperties(), msg, fixedClock);

        String objectKey = service.buildObjectKey(1003601, 1, "spec.pdf");

        assertEquals("20260825/1003601_1.pdf", objectKey);
    }

    @Test
    void uploadCallsS3ClientPutObjectWithBucketNameAndObjectKey() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());

        byte[] content = "dummy content".getBytes();
        service.upload("20260825/1003601_1.pdf", content, "application/pdf");

        verify(s3Client).putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class));
    }

    @Test
    void uploadWrapsSdkExceptionAsApplicationInternalException() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());
        when(s3Client.putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class)))
                .thenThrow(SdkException.create("connection refused", null));

        assertThrows(ApplicationInternalException.class,
                () -> service.upload("20260825/1003601_1.pdf", "dummy".getBytes(), "application/pdf"));
    }

    @Test
    void deleteCallsS3ClientDeleteObject() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());

        service.delete("20260825/1003601_1.pdf");

        verify(s3Client).deleteObject(any(java.util.function.Consumer.class));
    }

    @Test
    void deleteWrapsSdkExceptionAsApplicationInternalException() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());
        when(s3Client.deleteObject(any(java.util.function.Consumer.class)))
                .thenThrow(SdkException.create("connection refused", null));

        assertThrows(ApplicationInternalException.class, () -> service.delete("20260825/1003601_1.pdf"));
    }

    @Test
    void buildObjectKeyOmitsExtensionWhenFileNameHasNoExtension() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC);
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, new MailAttachmentStorageProperties(), msg, fixedClock);

        String objectKey = service.buildObjectKey(1003601, 1, "README");

        assertEquals("20260825/1003601_1", objectKey);
    }

    @Test
    void buildObjectKeyOmitsExtensionWhenFileNameEndsWithTrailingDot() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC);
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, new MailAttachmentStorageProperties(), msg, fixedClock);

        String objectKey = service.buildObjectKey(1003601, 1, "file.");

        assertEquals("20260825/1003601_1", objectKey);
    }
}
