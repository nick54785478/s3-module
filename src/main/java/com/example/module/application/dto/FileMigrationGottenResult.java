package com.example.module.application.dto;

import java.time.LocalDateTime;

/**
 * 兩段式檔案搬遷對帳結果 DTO (Application Layer - DTO)。
 * <p>
 * 嚴格作為純資料載體，承載處於搬遷中（{@code INITIALIZED}）狀態之檔案來源與目標 Bucket 資訊，
 * 供逾時補償對帳流程檢查正式區與暫存區物件存在性並修復狀態。
 *
 * @param fileId           檔案唯一識別碼
 * @param tenantId         所屬租戶識別碼
 * @param sourceBucket     來源暫存 Bucket 名稱
 * @param targetBucket     目標正式 Bucket 名稱（搬遷初始化時記錄，可為 null）
 * @param objectKey        S3 完整物件鍵值
 * @param originalFileName 原始檔案名稱
 * @param contentType      MIME 類型
 * @param contentLength    檔案位元組長度（可為 null）
 * @param status           目前生命週期狀態
 * @param createdAt        建立時間
 * @param updatedAt        最後更新時間
 */
public record FileMigrationGottenResult(
        String fileId,
        String tenantId,
        String sourceBucket,
        String targetBucket,
        String objectKey,
        String originalFileName,
        String contentType,
        Long contentLength,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
