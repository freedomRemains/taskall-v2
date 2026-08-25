package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailBatchProperties;

/**
 * AI呼び出し前に、明らかに案件/人材のメールでないものを除外する事前フィルタです(issue #98)。
 *
 * <p>
 * design doc「メール解析AIの実現案」の方針通り、件名・本文に事前フィルタキーワード
 * (デフォルト「単価」「勤務地」「スキル」「最寄り駅」)が1つも含まれないメールを除外し、
 * 古い順に並べ替えたうえで最大件数({@link MailBatchProperties#getMaxMailsPerRun()})まで
 * 切り詰める。これによりAI呼び出し回数(コスト)を抑える。
 * </p>
 */
@Service
public class MailPreFilterService {

    private final MailBatchProperties properties;

    public MailPreFilterService(MailBatchProperties properties) {
        this.properties = properties;
    }

    /**
     * 取得したメールのリストから、事前フィルタキーワードに一致しないものを除外し、
     * 古い順にソートして最大件数まで切り詰めて返却します。
     *
     * @param allMails IMAPで取得したメールのリスト
     * @return 事前フィルタ通過済みのメールリスト（古い順、最大maxMailsPerRun件）
     */
    public List<FetchedMail> filter(List<FetchedMail> allMails) {
        return allMails.stream()
                .filter(this::containsAnyKeyword)
                .sorted(Comparator.comparing(FetchedMail::receivedAt))
                .limit(properties.getMaxMailsPerRun())
                .toList();
    }

    /**
     * メールの件名・本文のいずれかに、事前フィルタキーワードが含まれるかを判定します。
     *
     * @param mail 判定対象のメール
     * @return キーワードが1つ以上含まれる場合true
     */
    private boolean containsAnyKeyword(FetchedMail mail) {
        String combinedText = mail.title() + "\n" + mail.body();
        return properties.getPreFilterKeywords().stream().anyMatch(combinedText::contains);
    }
}
