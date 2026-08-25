package com.freedom.taskall_v2.common.service.mailbatch;

import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailAddrVerificationProperties;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.util.MsgUtil;

import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.MimeUtility;

/**
 * jakarta.mail(実体はAngus Mail)を用いてIMAPメールボックスの全メールを取得する
 * {@link MailFetchService}実装クラスです(issue #98)。
 *
 * <p>
 * 監視対象メールアドレスは「Gmail」もしくは「平文認証の自社メールサーバ」のいずれかである前提は
 * {@link com.freedom.taskall_v2.common.service.mail.JavaMailMailboxAccessVerifier}(issue #96)と
 * 同じだが、接続確認のみを行うそちらとは異なり、本クラスは受信トレイの全メールの件名・本文・
 * 添付ファイルを実際に取得する。接続先判定ロジックが小規模であるため、issue #96実装からの
 * 共通化はせず、意図的に重複させている(YAGN方針)。
 * </p>
 */
@Service
public class JavaMailFetchService implements MailFetchService {

    private static final Logger logger = LoggerFactory.getLogger(JavaMailFetchService.class);

    private static final String GMAIL_HOST = "imap.gmail.com";
    private static final int GMAIL_PORT = 993;

    private final MailAddrVerificationProperties mailAddrVerificationProperties;
    private final MsgUtil msg;

    public JavaMailFetchService(MailAddrVerificationProperties mailAddrVerificationProperties) {
        this(mailAddrVerificationProperties, new MsgUtil());
    }

    @Autowired
    public JavaMailFetchService(MailAddrVerificationProperties mailAddrVerificationProperties, MsgUtil msg) {
        this.mailAddrVerificationProperties = mailAddrVerificationProperties;
        this.msg = msg;
    }

    @Override
    public List<FetchedMail> fetchAll(String mailAddress, String password) {

        // メールアドレスのドメイン部からGmail/自社メールサーバを判定し、接続先情報を決定する
        boolean gmail = isGmailDomain(mailAddress);
        String protocol = gmail ? "imaps" : "imap";
        String host = gmail ? GMAIL_HOST : mailAddrVerificationProperties.getPlainHost();
        int port = gmail ? GMAIL_PORT : mailAddrVerificationProperties.getPlainPort();

        // IMAPストアを取得し、受信トレイの全メールを順次取得する
        Session session = Session.getInstance(new Properties());
        try (Store store = session.getStore(protocol)) {
            store.connect(host, port, mailAddress, password);
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            try {
                List<FetchedMail> result = new ArrayList<>();
                for (Message message : inbox.getMessages()) {
                    result.add(toFetchedMail(message));
                }
                return result;
            } finally {
                inbox.close(false);
            }
        } catch (MessagingException e) {
            // issue #96のメールアドレス登録時に接続確認済みのはずのため、ここでの接続失敗は
            // 想定外の異常として扱いバッチを停止させる
            throw new ApplicationInternalException(msg.get("msg.err.common.mailBatch.imapFetchFailed", mailAddress), e);
        }
    }

    /**
     * jakarta.mail.Messageオブジェクトを、FetchedMail DTOへ変換します。
     */
    private FetchedMail toFetchedMail(Message message) throws MessagingException {
        String title = decodeHeaderText(message.getSubject());
        String fromAddress = message.getFrom() != null && message.getFrom().length > 0
                ? message.getFrom()[0].toString()
                : "";
        LocalDateTime receivedAt = message.getReceivedDate() != null
                ? message.getReceivedDate().toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()
                : LocalDateTime.now();

        StringBuilder bodyBuilder = new StringBuilder();
        List<FetchedAttachment> attachments = new ArrayList<>();
        try {
            collectBodyAndAttachments(message, bodyBuilder, attachments);
        } catch (Exception e) {
            // 本文/添付の解析失敗は、件名・送信元・受信日時だけでも後続処理(関連メール判定等)に
            // 使えるようにするため、バッチを停止させずログのみで継続する
            logger.warn(msg.get("msg.warn.common.mailBatch.bodyAndAttachmentParseFailed", fromAddress), e);
            // bodyBuilder/attachmentsは解析途中の状態か空のままとなるが、どこまで収集できたかに
            // 関わらず、件名・送信元・受信日時を含むFetchedMailを返すことで後続処理を継続可能にする
        }

        return new FetchedMail(title, bodyBuilder.toString(), fromAddress, receivedAt, attachments);
    }

    /**
     * メールの本文と添付ファイルを再帰的に収集します。
     */
    private void collectBodyAndAttachments(Part part, StringBuilder bodyBuilder, List<FetchedAttachment> attachments)
            throws Exception {
        // プレーンテキストまたはHTMLの本文パートを追加する
        if (part.isMimeType("text/plain") || part.isMimeType("text/html")) {
            Object content = part.getContent();
            if (content instanceof String stringContent) {
                bodyBuilder.append(stringContent).append("\n");
            }
            return;
        }
        // マルチパートメッセージの場合、各パートを再帰的に処理する
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                collectBodyAndAttachments(multipart.getBodyPart(i), bodyBuilder, attachments);
            }
            return;
        }
        // 添付ファイルの場合、バイト配列として取得する
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) && part.getFileName() != null) {
            try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
                part.getInputStream().transferTo(outputStream);
                attachments.add(new FetchedAttachment(decodeHeaderText(part.getFileName()), outputStream.toByteArray()));
            }
        }
    }

    /**
     * MIMEエンコードされたヘッダテキスト(件名・添付ファイル名など)をデコードします。
     */
    private String decodeHeaderText(String rawText) {
        if (rawText == null) {
            return "";
        }
        try {
            return MimeUtility.decodeText(rawText);
        } catch (Exception e) {
            return rawText;
        }
    }

    /**
     * メールアドレスのドメイン部が、Gmail(gmail.com/googlemail.com)かどうかを判定します
     * ({@link com.freedom.taskall_v2.common.service.mail.JavaMailMailboxAccessVerifier}と同じロジック)。
     */
    boolean isGmailDomain(String mailAddress) {
        int atIndex = mailAddress.lastIndexOf('@');
        if (atIndex < 0) {
            return false;
        }
        String domain = mailAddress.substring(atIndex + 1).toLowerCase(Locale.ROOT);
        return "gmail.com".equals(domain) || "googlemail.com".equals(domain);
    }
}
