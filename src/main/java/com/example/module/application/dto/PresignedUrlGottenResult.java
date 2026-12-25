package com.example.module.application.dto;

/**
 * 預簽名網址產出結果 DTO (Application Layer - DTO)。
 * <p>
 * 嚴格作為純資料載體，回傳簽發完成的預簽名 URL 及對應檔案位置資訊。
 *
 * @param fileId        對應檔案唯一識別碼
 * @param bucket        所屬 Bucket 名稱
 * @param objectKey     S3 完整物件鍵值
 * @param url           具時效性的 SigV4 預簽名網址
 * @param expiryMinutes 網址有效時長（分鐘）
 */
public record PresignedUrlGottenResult(
                String fileId,
                String bucket,
                String objectKey,
                String url,
                int expiryMinutes) {
}
