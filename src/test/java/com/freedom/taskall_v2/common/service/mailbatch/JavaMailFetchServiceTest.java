package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

import com.freedom.taskall_v2.common.config.MailAddrVerificationProperties;

class JavaMailFetchServiceTest {

    private final JavaMailFetchService service = new JavaMailFetchService(new MailAddrVerificationProperties());

    @Test
    void isGmailDomainDetectsGmailAndGooglemailDomains() {
        assertEquals(true, service.isGmailDomain("taro.yamada@gmail.com"));
        assertEquals(true, service.isGmailDomain("taro.yamada@googlemail.com"));
        assertFalse(service.isGmailDomain("taro.yamada@example.co.jp"));
    }

    @Test
    void isGmailDomainReturnsFalseForAddressWithoutAtSign() {
        assertFalse(service.isGmailDomain("not-an-address"));
    }
}
