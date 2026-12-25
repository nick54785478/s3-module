package com.example.module.application.command;

/**
 * 初始化分段上傳命令 (Application Layer - Command)。
 *
 * @param tenantId         所屬租戶識別碼（可為 null）
 * @param bucket           目標 Bucket 名稱（若為空白則採用系統預設 Bucket）
 * @param originalFileName 原始檔案名稱
 * @param contentType      MIME 類型（可為 null）
 */
public record InitiateMultipartUploadCommand(
                String tenantId,
                String bucket,
                String originalFileName,
                String contentType) {
}
