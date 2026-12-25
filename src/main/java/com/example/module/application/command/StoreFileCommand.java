package com.example.module.application.command;

import java.io.InputStream;

/**
 * 儲存單一檔案命令 (Application Layer - Command)。
 * <p>
 * 封裝由 Inbound UseCase 接收的純 Java 上傳參數，不包含任何 HTTP 或框架物件。
 *
 * @param tenantId         所屬租戶識別碼（可為 null，預設為 {@code default}）
 * @param bucket           目標 Bucket 名稱（必填，須先於儲存服務手動建立）
 * @param originalFileName 原始檔案名稱
 * @param contentType      MIME 類型（可為 null）
 * @param contentLength    檔案位元組長度
 * @param content          檔案內容串流
 */
public record StoreFileCommand(
        String tenantId,
        String bucket,
        String originalFileName,
        String contentType,
        long contentLength,
        InputStream content
) {
}
