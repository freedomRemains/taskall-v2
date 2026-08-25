package com.freedom.taskall_v2.common.service.ai;

import java.util.List;

/**
 * AI解析で抽出した人材情報(issue #98、JINZAIテーブルへの登録に使用)。
 */
public record JinzaiAttributes(
        String jinzaiName,
        String description,
        String station,
        Integer age,
        Integer billingRate,
        List<String> attrNames) {
}
