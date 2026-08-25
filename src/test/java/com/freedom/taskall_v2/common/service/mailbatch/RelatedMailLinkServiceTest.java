package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import com.freedom.taskall_v2.common.db.RecordQueryService;

@ExtendWith(MockitoExtension.class)
class RelatedMailLinkServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private RelatedMailLinkService service;

    @Test
    void updatesRelatedMailIdWhenTitleContainsExistingMailIdMarker() {
        InsertedMail mail = new InsertedMail("900", "【800】稼働状況確認のご回答", "本文\n【800】");
        LinkedHashMap<String, String> existingMailRow = new LinkedHashMap<>();
        existingMailRow.put("MAIL_ID", "800");
        java.util.ArrayList<LinkedHashMap<String, String>> existingMailList = new java.util.ArrayList<>();
        existingMailList.add(existingMailRow);
        when(recordQueryService.select(anyString(), anyList())).thenReturn(existingMailList);

        service.linkRelatedMails(List.of(mail));

        verify(jdbcTemplate, times(1)).update("UPDATE MAIL SET RELATED_MAIL_ID = ? WHERE MAIL_ID = ?", "800", "900");
    }

    @Test
    void doesNothingWhenNoMarkerPresent() {
        InsertedMail mail = new InsertedMail("900", "案件のご紹介", "本文のみ");

        service.linkRelatedMails(List.of(mail));

        verify(jdbcTemplate, never()).update(anyString(), anyString(), anyString());
    }

    @Test
    void doesNothingWhenReferencedMailIdDoesNotExist() {
        InsertedMail mail = new InsertedMail("900", "【999】稼働状況確認のご回答", "本文");
        java.util.ArrayList<LinkedHashMap<String, String>> emptyList = new java.util.ArrayList<>();
        when(recordQueryService.select(anyString(), anyList())).thenReturn(emptyList);

        service.linkRelatedMails(List.of(mail));

        verify(jdbcTemplate, never()).update(anyString(), anyString(), anyString());
    }
}
