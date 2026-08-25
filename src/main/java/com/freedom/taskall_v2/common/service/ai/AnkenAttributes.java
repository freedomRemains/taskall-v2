package com.freedom.taskall_v2.common.service.ai;

import java.util.List;

/**
 * AI解析で抽出した案件情報(issue #98、ANKENテーブルへの登録に使用)。
 */
public record AnkenAttributes(
        String ankenName,
        String description,
        String workPlace,
        String term,
        String age,
        String billingRate,
        Integer minRateNum,
        Integer maxRateNum,
        Integer recruitNum,
        List<String> attrNames) {
}
