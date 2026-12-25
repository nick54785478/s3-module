package com.example.module.application.command;

/**
 * 簽發預簽名上傳連結命令 (Application Layer - Command)。
 *
 * @param tenantId         所屬租戶識別碼（可為 null）
 * @param bucket           目標 Bucket 名稱（若為空白則採用系統預設 Bucket）
 * @param originalFileName 原始檔案名稱
 * @param contentType      預期 MIME 類型（可為 null）
 * @param expiryMinutes    預簽名網址有效時長（分鐘）
 */
public record GeneratePresignedUploadCommand(
                String tenantId,
                String bucket,
                String originalFileName,
                String contentType,
                int expiryMinutes) {
}
