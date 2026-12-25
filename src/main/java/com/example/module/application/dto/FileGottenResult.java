package com.example.module.application.dto;

import java.time.LocalDateTime;

/**
 * 檔案中繼資料查詢結果 DTO (Application Layer - DTO)。
 * <p>
 * 嚴格作為純資料載體，承載已儲存或待上傳檔案的中繼資料資訊，不內含任何轉換邏輯。
 *
 * @param fileId           檔案唯一識別碼
 * @param tenantId         所屬租戶識別碼
 * @param bucket           所屬 S3 Bucket 名稱
 * @param objectKey        S3 完整物件鍵值
 * @param originalFileName 原始檔案名稱
 * @param contentType      MIME 類型
 * @param contentLength    檔案位元組長度（預簽名待上傳階段可為 null）
 * @param status           檔案狀態（如 {@code ACTIVE}、{@code PENDING_UPLOAD}、{@code ABORTED}）
 * @param createdAt        建立時間
 * @param updatedAt        最後更新時間
 */
public record FileGottenResult(
        String fileId,
        String tenantId,
        String bucket,
        String objectKey,
        String originalFileName,
        String contentType,
        Long contentLength,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
