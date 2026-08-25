package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.freedom.taskall_v2.common.util.MsgUtil;

class TikaAttachmentTextExtractorTest {

    private final TikaAttachmentTextExtractor extractor = new TikaAttachmentTextExtractor(new MsgUtil());

    @Test
    void extractsTextFromPlainTextFile() {
        byte[] content = "案件名: テスト案件\n募集人数: 2名".getBytes(StandardCharsets.UTF_8);

        String text = extractor.extractText(content, "anken.txt");

        assertTrue(text.contains("テスト案件"));
    }

    @Test
    void returnsEmptyStringForUnparseableContent() {
        byte[] garbage = new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x01, 0x02 };

        String text = extractor.extractText(garbage, "broken.pdf");

        assertEquals("", text);
    }
}
