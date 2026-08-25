package com.freedom.taskall_v2.common.service.mailbatch;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.freedom.taskall_v2.common.config.MailBatchProperties;

/**
 * メール解析バッチ(issue #98)を、design docで確定した「毎日午前3時」に実行するスケジューラです。
 * cron式は{@link MailBatchProperties#getCronExpression()}(デフォルト{@code 0 0 3 * * *})から
 * 取得するため、環境変数で実行時刻を変更できる。
 */
@Component
public class MailAnalysisBatchScheduler {

    private final MailAnalysisBatchService mailAnalysisBatchService;

    public MailAnalysisBatchScheduler(MailAnalysisBatchService mailAnalysisBatchService) {
        this.mailAnalysisBatchService = mailAnalysisBatchService;
    }

    @Scheduled(cron = "#{mailBatchProperties.cronExpression}")
    public void run() {
        mailAnalysisBatchService.runForAllAccounts();
    }
}
