package com.freedom.taskall_v2.common.service.mailbatch;

import java.io.ByteArrayInputStream;

import org.apache.tika.Tika;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * Apache Tikaを使用して添付ファイル(PDF/Word/Excel/テキスト等)からテキストを抽出する
 * {@link AttachmentTextExtractor}実装クラスです(issue #98)。
 */
@Service
public class TikaAttachmentTextExtractor implements AttachmentTextExtractor {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(TikaAttachmentTextExtractor.class);

    private final MsgUtil msg;
    private final Tika tika;

    public TikaAttachmentTextExtractor() {
        this(new MsgUtil());
    }

    public TikaAttachmentTextExtractor(MsgUtil msg) {
        this.msg = msg;
        this.tika = new Tika();
    }

    @Override
    public String extractText(byte[] content, String fileName) {
        try (ByteArrayInputStream inputStream = new ByteArrayInputStream(content)) {
            // Apache Tikaを使用してファイルからテキストを抽出する
            return tika.parseToString(inputStream);
        } catch (Exception e) {
            // 添付ファイルの形式が非対応・破損している場合はバッチを継続させるためWARNログのみ出力する
            LOGGER.warn(msg.get("msg.warn.common.mailBatch.attachmentParseFailed", fileName), e);
            return "";
        }
    }
}
