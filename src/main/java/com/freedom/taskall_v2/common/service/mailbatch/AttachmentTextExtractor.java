package com.freedom.taskall_v2.common.service.mailbatch;

/**
 * メール添付ファイルのバイナリからテキストを抽出するインタフェースです(issue #98)。
 */
public interface AttachmentTextExtractor {

    /**
     * 添付ファイルのバイト列からテキストを抽出します。抽出に失敗した場合(非対応形式・破損した
     * ファイル等)は例外をスローせず、空文字列を返します。1件の添付ファイルの解析失敗によって
     * バッチ全体が異常終了することを避けるためです。
     *
     * @param content  添付ファイルのバイト列
     * @param fileName 添付ファイル名(拡張子からのMIMEタイプ推定に使用)
     */
    String extractText(byte[] content, String fileName);
}
