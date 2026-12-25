package com.example.module.application.query;

/**
 * 簽發預簽名下載或預覽網址查詢物件 (Application Layer - Query)。
 *
 * @param fileId        檔案唯一識別碼
 * @param download      {@code true} 為附件下載；{@code false} 為瀏覽器內預覽
 * @param expiryMinutes 預簽名網址有效時長（分鐘）
 */
public record GetPresignedDownloadQuery(
                String fileId,
                boolean download,
                int expiryMinutes) {
}
