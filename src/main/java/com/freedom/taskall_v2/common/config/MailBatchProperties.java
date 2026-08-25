package com.freedom.taskall_v2.common.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * メール解析バッチ(issue #98)の実行スケジュール・保持期間に関する設定を保持するクラスです。
 *
 * <p>
 * 「taskall.mail-batch」配下の値をバインドします。デフォルト値は
 * documents/design/2000009_comp_mypage_design.mdで確定した仕様(毎日3時実行、未参照メール
 * 3日、案件14日で失注扱い、MAIL_MATCHING14日、全テーブル60日で物理削除)をそのまま採用しており、
 * 環境変数を設定しない限りローカル・本番とも同じ値で動作する。
 * </p>
 */
@Component
@ConfigurationProperties(prefix = "taskall.mail-batch")
public class MailBatchProperties {

    /** バッチの実行スケジュール(Spring cron形式)。デフォルトは毎日3時 */
    private String cronExpression = "0 0 3 * * *";

    /** どの案件/人材からも参照されていないMAIL行を削除するまでの日数 */
    private int unreferencedMailRetentionDays = 3;

    /** ANKENのSTATUSを「募集中」から「失注」へ自動遷移させるまでの経過日数 */
    private int ankenExpiryDays = 14;

    /** SALES_ANKENから参照されていないMAIL_MATCHING行を削除するまでの日数 */
    private int mailMatchingRetentionDays = 14;

    /** MAIL/ANKEN/JINZAI/MAIL_MATCHING/SALES_ANKENを無条件に物理削除するまでの日数 */
    private int blanketRetentionDays = 60;

    /** 1回のバッチ実行で処理する(事前フィルタ通過済みの)メールの最大件数 */
    private int maxMailsPerRun = 50;

    /** 1回のバッチ実行で新規登録する案件(ANKEN)の最大件数 */
    private int maxAnkenPerRun = 10;

    /** 1回のバッチ実行で新規登録する人材(JINZAI)の最大件数 */
    private int maxJinzaiPerRun = 10;

    /** 事前フィルタで、件名・本文にこれらのいずれかが含まれないメールを除外するためのキーワード */
    private List<String> preFilterKeywords = List.of("単価", "勤務地", "スキル", "最寄り駅");

    public String getCronExpression() {
        return cronExpression;
    }

    public void setCronExpression(String cronExpression) {
        this.cronExpression = cronExpression;
    }

    public int getUnreferencedMailRetentionDays() {
        return unreferencedMailRetentionDays;
    }

    public void setUnreferencedMailRetentionDays(int unreferencedMailRetentionDays) {
        this.unreferencedMailRetentionDays = unreferencedMailRetentionDays;
    }

    public int getAnkenExpiryDays() {
        return ankenExpiryDays;
    }

    public void setAnkenExpiryDays(int ankenExpiryDays) {
        this.ankenExpiryDays = ankenExpiryDays;
    }

    public int getMailMatchingRetentionDays() {
        return mailMatchingRetentionDays;
    }

    public void setMailMatchingRetentionDays(int mailMatchingRetentionDays) {
        this.mailMatchingRetentionDays = mailMatchingRetentionDays;
    }

    public int getBlanketRetentionDays() {
        return blanketRetentionDays;
    }

    public void setBlanketRetentionDays(int blanketRetentionDays) {
        this.blanketRetentionDays = blanketRetentionDays;
    }

    public int getMaxMailsPerRun() {
        return maxMailsPerRun;
    }

    public void setMaxMailsPerRun(int maxMailsPerRun) {
        this.maxMailsPerRun = maxMailsPerRun;
    }

    public int getMaxAnkenPerRun() {
        return maxAnkenPerRun;
    }

    public void setMaxAnkenPerRun(int maxAnkenPerRun) {
        this.maxAnkenPerRun = maxAnkenPerRun;
    }

    public int getMaxJinzaiPerRun() {
        return maxJinzaiPerRun;
    }

    public void setMaxJinzaiPerRun(int maxJinzaiPerRun) {
        this.maxJinzaiPerRun = maxJinzaiPerRun;
    }

    public List<String> getPreFilterKeywords() {
        return preFilterKeywords;
    }

    public void setPreFilterKeywords(List<String> preFilterKeywords) {
        this.preFilterKeywords = preFilterKeywords;
    }
}
