package com.example.module.application.command;

import java.util.Map;

/**
 * 完成分段上傳命令 (Application Layer - Command)。
 *
 * @param uploadId      分段上傳識別碼
 * @param partETags     各分段序號與 ETag 對應表
 * @param contentLength 合併後檔案總位元組長度（選填，用於更新中繼資料）
 */
public record CompleteMultipartUploadCommand(
                String uploadId,
                Map<Integer, String> partETags,
                Long contentLength) {
}
