package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.service.mail.MailAddrEncryptionService;
import com.freedom.taskall_v2.common.util.MsgUtil;
import com.freedom.taskall_v2.web.service.MailAddrInAccntService;

/**
 * メール解析バッチ(issue #98)全体のオーケストレーションを行うサービスです。
 *
 * <p>
 * 登録済みの監視対象メールアドレス(アカウント)を1件ずつ処理し、IMAP取得→事前フィルタ→
 * AI解析(ANKEN/JINZAI/MAIL登録)→関連メール紐づけ→マッチングの一連のパイプラインを実行する。
 * 1アカウントの処理で例外が発生しても、他のアカウントの処理は継続する(1社のメールボックス障害で
 * 全社の解析が止まることを避けるため)。保持期間のクリーンアップは、アカウントごとではなくDB全体に
 * 対して1回のみ実行する。
 * </p>
 */
@Service
public class MailAnalysisBatchService {

    private static final Logger LOGGER = LoggerFactory.getLogger(MailAnalysisBatchService.class);

    private final MailAddrInAccntService mailAddrInAccntService;
    private final MailAddrEncryptionService mailAddrEncryptionService;
    private final MailFetchService mailFetchService;
    private final MailPreFilterService mailPreFilterService;
    private final AnkenJinzaiExtractionService ankenJinzaiExtractionService;
    private final RelatedMailLinkService relatedMailLinkService;
    private final AnkenJinzaiMatchingService ankenJinzaiMatchingService;
    private final MailRetentionCleanupService mailRetentionCleanupService;
    private final MsgUtil msg;

    public MailAnalysisBatchService(MailAddrInAccntService mailAddrInAccntService,
            MailAddrEncryptionService mailAddrEncryptionService, MailFetchService mailFetchService,
            MailPreFilterService mailPreFilterService, AnkenJinzaiExtractionService ankenJinzaiExtractionService,
            RelatedMailLinkService relatedMailLinkService, AnkenJinzaiMatchingService ankenJinzaiMatchingService,
            MailRetentionCleanupService mailRetentionCleanupService, MsgUtil msg) {
        this.mailAddrInAccntService = mailAddrInAccntService;
        this.mailAddrEncryptionService = mailAddrEncryptionService;
        this.mailFetchService = mailFetchService;
        this.mailPreFilterService = mailPreFilterService;
        this.ankenJinzaiExtractionService = ankenJinzaiExtractionService;
        this.relatedMailLinkService = relatedMailLinkService;
        this.ankenJinzaiMatchingService = ankenJinzaiMatchingService;
        this.mailRetentionCleanupService = mailRetentionCleanupService;
        this.msg = msg;
    }

    /**
     * 登録済みの全監視対象メールアドレスについて、メール解析パイプライン全体を実行します。
     * 各アカウントの処理が完了した後、保持期間に基づくクリーンアップをDB全体に対して1回実行します。
     */
    public void runForAllAccounts() {
        // 登録済みの監視対象メールアドレスを全件取得
        List<LinkedHashMap<String, String>> accounts = mailAddrInAccntService.findAll();

        // 各アカウントを順次処理
        for (LinkedHashMap<String, String> account : accounts) {
            String accountId = account.get("ACCNT_ID");
            try {
                processAccount(accountId, account.get("MAIL_ADDR"), account.get("PASSWORD_ENC"));
            } catch (Exception e) {
                // 1アカウントの処理失敗でバッチ全体を止めないよう、WARNログのみ出力し次のアカウントへ進む
                LOGGER.warn(msg.get("msg.warn.common.mailBatch.accountProcessingFailed", accountId), e);
            }
        }

        // 全アカウントの処理完了後、保持期間に基づくクリーンアップをDB全体に対して1回実行
        mailRetentionCleanupService.cleanup();
    }

    /**
     * 1アカウント分のメール解析パイプラインを実行します。
     * IMAP取得→事前フィルタ→AI解析(ANKEN/JINZAI/MAIL登録)→関連メール紐づけ→マッチングの順で処理します。
     */
    private void processAccount(String accountId, String mailAddress, String encryptedPassword) {
        // パスワード復号
        String password = mailAddrEncryptionService.decrypt(encryptedPassword);

        // IMAPで全メールを取得
        List<FetchedMail> allMails = mailFetchService.fetchAll(mailAddress, password);

        // 事前フィルタ(キーワード不一致除外・古い順ソート・件数制限)
        List<FetchedMail> filteredMails = mailPreFilterService.filter(allMails);

        // AI解析でANKEN/JINZAI/MAILを登録
        ExtractionResult extractionResult = ankenJinzaiExtractionService.extract(accountId, filteredMails);

        // 【】マーカーによる関連メール紐づけ
        relatedMailLinkService.linkRelatedMails(extractionResult.insertedMails());

        // 案件×人材のマッチング判定とMAIL_MATCHING登録
        ankenJinzaiMatchingService.match(extractionResult.ankenList(), extractionResult.jinzaiList());
    }
}
