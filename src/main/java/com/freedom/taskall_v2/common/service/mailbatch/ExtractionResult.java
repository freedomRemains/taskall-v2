package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * {@link AnkenJinzaiExtractionService#extract(String, List)}の実行結果です(issue #98)。
 * {@code insertedMails}は{@code ankenList}/{@code jinzaiList}経由で登録したMAIL行の件名・本文を
 * 保持し、Task 12(関連メール判定)がDBを再検索せずに済むようにするためのものです。
 */
public record ExtractionResult(List<ExtractedAnken> ankenList, List<ExtractedJinzai> jinzaiList,
        List<InsertedMail> insertedMails) {
}
