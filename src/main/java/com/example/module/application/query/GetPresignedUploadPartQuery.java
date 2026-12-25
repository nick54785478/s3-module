package com.example.module.application.query;

/**
 * 簽發分段上傳預簽名網址查詢物件 (Application Layer - Query)。
 *
 * @param uploadId      分段上傳識別碼
 * @param partNumber    分段序號（1 ~ 10000）
 * @param expiryMinutes 預簽名網址有效時長（分鐘）
 */
public record GetPresignedUploadPartQuery(
                String uploadId,
                int partNumber,
                int expiryMinutes) {
}
