package com.example.module.application.command;

/**
 * 複製既有檔案命令 (Application Layer - Command)。
 *
 * @param sourceFileId   來源檔案唯一識別碼
 * @param targetTenantId 目標租戶識別碼（若為空白則沿用來源租戶）
 * @param targetBucket   目標 Bucket 名稱（若為空白則沿用來源 Bucket）
 * @param targetFileName 目標檔名（若為空白則沿用來源檔名）
 */
public record CloneFileCommand(
        String sourceFileId,
        String targetTenantId,
        String targetBucket,
        String targetFileName
) {
}
