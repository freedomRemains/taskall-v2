package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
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

import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.util.MsgUtil;

@ExtendWith(MockitoExtension.class)
class AnkenJinzaiMatchingServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private AiTextAnalysisClient aiTextAnalysisClient;

    private AnkenJinzaiMatchingService service;

    private void setUpService() {
        service = new AnkenJinzaiMatchingService(recordQueryService, jdbcTemplate, aiTextAnalysisClient, new MsgUtil());
    }

    @Test
    void insertsMailMatchingRowWhenFootcutAndAiJudgmentBothPass() {
        setUpService();
        ExtractedAnken anken = new ExtractedAnken("500", "900", List.of("Java"));
        ExtractedJinzai jinzai = new ExtractedJinzai("600", "901", List.of("Java"));

        // 呼び出し順: (1)ANKEN本体, (2)ATTR_IN_ANKEN(属性なし=足切りの属性チェックをスキップさせる),
        // (3)JINZAI本体, (4)ATTR_IN_JINZAI(属性なし), (5)既存MAIL_MATCHING重複チェック(なし)
        LinkedHashMap<String, String> ankenRow = ankenRow("500", "60", "80");
        LinkedHashMap<String, String> jinzaiRow = jinzaiRow("600", "70");
        ArrayList<LinkedHashMap<String, String>> ankenResult = new ArrayList<>();
        ankenResult.add(ankenRow);
        ArrayList<LinkedHashMap<String, String>> jinzaiResult = new ArrayList<>();
        jinzaiResult.add(jinzaiRow);
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(ankenResult)
                .thenReturn(new ArrayList<>())
                .thenReturn(jinzaiResult)
                .thenReturn(new ArrayList<>())
                .thenReturn(new ArrayList<>());
        when(aiTextAnalysisClient.matches(any(), any())).thenReturn(true);

        service.match(List.of(anken), List.of(jinzai));

        verify(jdbcTemplate, times(1)).update(anyString(), eq("900"), eq("901"), anyString(), anyString(), anyString(),
                anyString());
    }

    @Test
    void skipsAiCallWhenBillingRateOutOfRange() {
        setUpService();
        ExtractedAnken anken = new ExtractedAnken("500", "900", List.of("Java"));
        ExtractedJinzai jinzai = new ExtractedJinzai("600", "901", List.of("Java"));

        // 呼び出し順: (1)ANKEN本体, (2)ATTR_IN_ANKEN, (3)JINZAI本体, (4)ATTR_IN_JINZAI。
        // 単金レンジ足切りで弾かれるため、既存MAIL_MATCHING重複チェックのSELECTまでは到達しない
        LinkedHashMap<String, String> ankenRow = ankenRow("500", "60", "80");
        LinkedHashMap<String, String> jinzaiRow = jinzaiRow("600", "150");
        ArrayList<LinkedHashMap<String, String>> ankenResult = new ArrayList<>();
        ankenResult.add(ankenRow);
        ArrayList<LinkedHashMap<String, String>> jinzaiResult = new ArrayList<>();
        jinzaiResult.add(jinzaiRow);
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(ankenResult)
                .thenReturn(new ArrayList<>())
                .thenReturn(jinzaiResult)
                .thenReturn(new ArrayList<>());

        service.match(List.of(anken), List.of(jinzai));

        verify(aiTextAnalysisClient, never()).matches(any(), any());
    }

    private LinkedHashMap<String, String> ankenRow(String ankenId, String minRate, String maxRate) {
        LinkedHashMap<String, String> row = new LinkedHashMap<>();
        row.put("ANKEN_ID", ankenId);
        row.put("ANKEN_NAME", "案件A");
        row.put("DESCRIPTION", "");
        row.put("WORK_PLACE", "");
        row.put("TERM", "");
        row.put("AGE", "");
        row.put("BILLING_RATE", "");
        row.put("MIN_RATE_NUM", minRate);
        row.put("MAX_RATE_NUM", maxRate);
        row.put("RECRUIT_NUM", "1");
        return row;
    }

    private LinkedHashMap<String, String> jinzaiRow(String jinzaiId, String billingRate) {
        LinkedHashMap<String, String> row = new LinkedHashMap<>();
        row.put("JINZAI_ID", jinzaiId);
        row.put("JINZAI_NAME", "人材A");
        row.put("DESCRIPTION", "");
        row.put("STATION", "");
        row.put("AGE", "");
        row.put("BILLING_RATE", billingRate);
        return row;
    }

    private static String anyString() {
        return org.mockito.ArgumentMatchers.anyString();
    }

    private static <T> T eq(T value) {
        return org.mockito.ArgumentMatchers.eq(value);
    }
}
