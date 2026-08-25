package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * 1回のバッチ実行で新規登録した案件メール1件分の情報です(issue #98)。マッチング(Task 13)で
 * DBを再検索せずに済むよう、抽出結果をメモリ上に保持しておくためのDTOです。
 */
public record ExtractedAnken(String ankenId, String mailId, List<String> attrNames) {
}
