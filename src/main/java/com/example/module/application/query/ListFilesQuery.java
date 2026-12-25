package com.example.module.application.query;

/**
 * 分頁列舉檔案查詢物件 (Application Layer - Query)。
 *
 * @param bucket     目標 Bucket 名稱（必填）
 * @param prefix     物件前綴篩選條件（可為 null）
 * @param startAfter 分頁游標起始鍵值（可為 null）
 * @param maxKeys    單頁最大筆數
 */
public record ListFilesQuery(
        String bucket,
        String prefix,
        String startAfter,
        int maxKeys
) {
}
