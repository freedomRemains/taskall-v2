package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisResult;
import com.freedom.taskall_v2.common.service.ai.AnkenAttributes;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

@ExtendWith(MockitoExtension.class)
class AnkenJinzaiExtractionServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private AiTextAnalysisClient aiTextAnalysisClient;
    @Mock
    private AttachmentTextExtractor attachmentTextExtractor;
    @Mock
    private MailAttachmentStorageService mailAttachmentStorageService;

    private MailBatchProperties mailBatchProperties;
    private MsgUtil msg;

    @InjectMocks
    private AnkenJinzaiExtractionService service;

    @BeforeEach
    void setUp() {
        mailBatchProperties = new MailBatchProperties();
        msg = new MsgUtil();
        service = new AnkenJinzaiExtractionService(recordQueryService, jdbcTemplate, aiTextAnalysisClient,
                attachmentTextExtractor, mailAttachmentStorageService, mailBatchProperties, msg);
    }

    @Test
    void extractsAnkenAndInsertsMailAndAnkenRows() {
        FetchedMail mail = new FetchedMail("【案件】金融PJT", "単価70万〜90万", "sender@example.com",
                LocalDateTime.of(2026, 8, 1, 10, 0), List.of());

        AnkenAttributes ankenAttributes = new AnkenAttributes("金融PJT", "詳細設計", "東京", "12ヶ月", "不問", "70万〜90万",
                70, 90, 3, List.of());
        when(aiTextAnalysisClient.analyze(anyString(), anyString(), anyList()))
                .thenReturn(AiTextAnalysisResult.forAnken(ankenAttributes));

        // 重複チェック(既存ANKEN検索)は0件、案件登録後の再取得は1件を返す
        java.util.ArrayList<LinkedHashMap<String, String>> emptyList = new java.util.ArrayList<>();
        java.util.ArrayList<LinkedHashMap<String, String>> ankenRow = new java.util.ArrayList<>();
        ankenRow.add(rowOf("ANKEN_ID", "500"));
        java.util.ArrayList<LinkedHashMap<String, String>> mailRow = new java.util.ArrayList<>();
        mailRow.add(rowOf("MAIL_ID", "900"));
        
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(emptyList)
                .thenReturn(ankenRow)
                .thenReturn(mailRow);

        ExtractionResult result = service.extract("100", List.of(mail));

        assertEquals(1, result.ankenList().size());
        assertEquals("500", result.ankenList().get(0).ankenId());
        assertEquals("900", result.ankenList().get(0).mailId());
    }

    private LinkedHashMap<String, String> rowOf(String key, String value) {
        LinkedHashMap<String, String> row = new LinkedHashMap<>();
        row.put(key, value);
        return row;
    }
}
