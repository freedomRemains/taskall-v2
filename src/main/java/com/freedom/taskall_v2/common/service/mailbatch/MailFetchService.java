package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * 監視対象メールアドレスのメールボックスから、全メールを取得するインタフェースです(issue #98)。
 */
public interface MailFetchService {

    /**
     * 指定されたメールアドレス・パスワードでIMAP接続し、受信トレイの全メールを取得します。
     *
     * @param mailAddress 監視対象メールアドレス(復号済み)
     * @param password    監視対象メールアドレスのパスワード(復号済み平文)
     */
    List<FetchedMail> fetchAll(String mailAddress, String password);
}
