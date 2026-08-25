package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.freedom.taskall_v2.common.service.mail.MailAddrEncryptionService;
import com.freedom.taskall_v2.common.util.MsgUtil;
import com.freedom.taskall_v2.web.service.MailAddrInAccntService;

@ExtendWith(MockitoExtension.class)
class MailAnalysisBatchServiceTest {

    @Mock
    private MailAddrInAccntService mailAddrInAccntService;
    @Mock
    private MailAddrEncryptionService mailAddrEncryptionService;
    @Mock
    private MailFetchService mailFetchService;
    @Mock
    private MailPreFilterService mailPreFilterService;
    @Mock
    private AnkenJinzaiExtractionService ankenJinzaiExtractionService;
    @Mock
    private RelatedMailLinkService relatedMailLinkService;
    @Mock
    private AnkenJinzaiMatchingService ankenJinzaiMatchingService;
    @Mock
    private MailRetentionCleanupService mailRetentionCleanupService;

    private MailAnalysisBatchService service;

    @BeforeEach
    void setUp() {
        service = new MailAnalysisBatchService(mailAddrInAccntService, mailAddrEncryptionService, mailFetchService,
                mailPreFilterService, ankenJinzaiExtractionService, relatedMailLinkService, ankenJinzaiMatchingService,
                mailRetentionCleanupService, new MsgUtil());
    }

    @Test
    void processesAllAccountsAndRunsCleanupOnce() {
        LinkedHashMap<String, String> accountRow = new LinkedHashMap<>();
        accountRow.put("ACCNT_ID", "100");
        accountRow.put("MAIL_ADDR", "taro@example.com");
        accountRow.put("PASSWORD_ENC", "encrypted");
        when(mailAddrInAccntService.findAll()).thenReturn(List.of(accountRow));
        when(mailAddrEncryptionService.decrypt("encrypted")).thenReturn("plainPassword");
        when(mailFetchService.fetchAll("taro@example.com", "plainPassword")).thenReturn(List.of());
        when(mailPreFilterService.filter(anyList())).thenReturn(List.of());
        when(ankenJinzaiExtractionService.extract(anyString(), anyList()))
                .thenReturn(new ExtractionResult(List.of(), List.of(), List.of()));

        service.runForAllAccounts();

        verify(ankenJinzaiExtractionService, times(1)).extract("100", List.of());
        verify(relatedMailLinkService, times(1)).linkRelatedMails(List.of());
        verify(ankenJinzaiMatchingService, times(1)).match(List.of(), List.of());
        verify(mailRetentionCleanupService, times(1)).cleanup();
    }

    @Test
    void continuesToNextAccountWhenOneAccountFails() {
        LinkedHashMap<String, String> failingAccount = new LinkedHashMap<>();
        failingAccount.put("ACCNT_ID", "100");
        failingAccount.put("MAIL_ADDR", "taro@example.com");
        failingAccount.put("PASSWORD_ENC", "encrypted");
        LinkedHashMap<String, String> okAccount = new LinkedHashMap<>();
        okAccount.put("ACCNT_ID", "200");
        okAccount.put("MAIL_ADDR", "jiro@example.com");
        okAccount.put("PASSWORD_ENC", "encrypted2");
        when(mailAddrInAccntService.findAll()).thenReturn(List.of(failingAccount, okAccount));
        when(mailAddrEncryptionService.decrypt("encrypted")).thenThrow(new RuntimeException("decryption failed"));
        when(mailAddrEncryptionService.decrypt("encrypted2")).thenReturn("plainPassword2");
        when(mailFetchService.fetchAll("jiro@example.com", "plainPassword2")).thenReturn(List.of());
        when(mailPreFilterService.filter(anyList())).thenReturn(List.of());
        when(ankenJinzaiExtractionService.extract(anyString(), anyList()))
                .thenReturn(new ExtractionResult(List.of(), List.of(), List.of()));

        assertDoesNotThrow(() -> service.runForAllAccounts());

        verify(ankenJinzaiExtractionService, times(1)).extract("200", List.of());
        verify(mailRetentionCleanupService, times(1)).cleanup();
    }
}
