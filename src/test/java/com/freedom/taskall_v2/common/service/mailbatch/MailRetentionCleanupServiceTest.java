package com.freedom.taskall_v2.common.service.mailbatch;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

@ExtendWith(MockitoExtension.class)
class MailRetentionCleanupServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private MailAttachmentStorageService mailAttachmentStorageService;

    private MailRetentionCleanupService service;

    @Test
    void deletesUnreferencedMailAttachmentsBeforeDeletingMailRows() {
        MailBatchProperties properties = new MailBatchProperties();
        service = new MailRetentionCleanupService(recordQueryService, jdbcTemplate, mailAttachmentStorageService,
                properties, new MsgUtil());

        LinkedHashMap<String, String> expiredMail = new LinkedHashMap<>();
        expiredMail.put("MAIL_ID", "900");
        expiredMail.put("ATTACHMENT_PATH", "20260801/900_1.pdf,20260801/900_2.pdf");
        // 1回目=未参照メール検索、以降のfindExpiredのSELECTは空リストを返す
        ArrayList<LinkedHashMap<String, String>> firstResult = new ArrayList<>();
        firstResult.add(expiredMail);
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(firstResult)
                .thenReturn(new ArrayList<>());

        service.cleanup();

        verify(mailAttachmentStorageService, times(1)).delete("20260801/900_1.pdf");
        verify(mailAttachmentStorageService, times(1)).delete("20260801/900_2.pdf");
        verify(jdbcTemplate, times(1)).update(anyString(), eq("900"));
    }

    private static String anyString() {
        return org.mockito.ArgumentMatchers.anyString();
    }

    private static <T> T eq(T value) {
        return org.mockito.ArgumentMatchers.eq(value);
    }
}
