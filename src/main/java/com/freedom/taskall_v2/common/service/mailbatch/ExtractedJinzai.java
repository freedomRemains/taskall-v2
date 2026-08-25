package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * 1回のバッチ実行で新規登録した人材メール1件分の情報です(issue #98)。
 */
public record ExtractedJinzai(String jinzaiId, String mailId, List<String> attrNames) {
}
