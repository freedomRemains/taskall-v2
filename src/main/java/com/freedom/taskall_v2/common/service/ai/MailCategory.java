package com.freedom.taskall_v2.common.service.ai;

/**
 * AI解析によるメール分類結果(issue #98)。
 */
public enum MailCategory {

    /** 案件情報のメール */
    ANKEN,

    /** 人材情報のメール */
    JINZAI,

    /** 案件・人材のいずれにも該当しないメール */
    UNRELATED
}
