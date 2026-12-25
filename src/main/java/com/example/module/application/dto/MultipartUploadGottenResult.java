package com.example.module.application.dto;

import java.time.LocalDateTime;

/**
 * 分段上傳工作階段結果 DTO (Application Layer - DTO)。
 * <p>
 * 嚴格作為純資料載體，表示大檔案分段上傳工作階段的追蹤狀態。
 *
 * @param uploadId         S3 分段上傳唯一識別碼
 * @param fileId           關聯檔案唯一識別碼
 * @param tenantId         所屬租戶識別碼
 * @param bucket           所屬 Bucket 名稱
 * @param objectKey        S3 完整物件鍵值
 * @param originalFileName 原始檔案名稱
 * @param contentType      MIME 類型
 * @param status           分段工作階段狀態（{@code INITIATED}、{@code COMPLETED}、{@code ABORTED}）
 * @param createdAt        建立時間
 * @param updatedAt        最後更新時間
 */
public record MultipartUploadGottenResult(
                String uploadId,
                String fileId,
                String tenantId,
                String bucket,
                String objectKey,
                String originalFileName,
                String contentType,
                String status,
                LocalDateTime createdAt,
                LocalDateTime updatedAt) {
}
