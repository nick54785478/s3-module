package com.example.module.application.query;

/**
 * 依檔案識別碼查詢或下載檔案查詢物件 (Application Layer - Query)。
 *
 * @param fileId 檔案唯一識別碼
 */
public record GetFileQuery(
        String fileId
) {
}
