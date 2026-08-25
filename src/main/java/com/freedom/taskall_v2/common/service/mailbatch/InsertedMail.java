package com.freedom.taskall_v2.common.service.mailbatch;

/**
 * このバッチ実行でMAILテーブルへ新規登録した1行分の、関連メール判定(Task 12)に必要な情報です
 * (issue #98)。
 */
public record InsertedMail(String mailId, String title, String body) {
}
