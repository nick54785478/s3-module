package com.example.module.application.command;

import java.io.InputStream;

/**
 * 檔案內容串流上傳命令 (Application Layer - Command)。
 * <p>
 * 嚴格維持純 Java 結構，不依賴 Spring Web {@code MultipartFile} 等技術框架物件，
 * 以便 HTTP Controller、排程或訊息消費者皆可共用相同的 {@code BlobStorageManagerPort} 合約。
 *
 * @param content          檔案內容資料流（由呼叫端負責關閉）
 * @param contentLength    檔案位元組長度（須大於等於 0）
 * @param originalFileName 原始檔名（用於推導副檔名與預覽用 Content-Type）
 * @param contentType      原始 MIME 類型（可為 null，系統將依副檔名自動補全）
 */
public record UploadFileContentCommand(
        InputStream content,
        long contentLength,
        String originalFileName,
        String contentType
) {
}
