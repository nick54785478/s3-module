package com.example.module.presentation.resource.in;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 複製檔案請求載體 (Presentation Layer - Request Resource)。
 *
 * @param targetTenantId 目標租戶識別碼（選填，預設沿用來源）
 * @param targetBucket   目標 Bucket 名稱（選填，預設沿用來源）
 * @param targetFileName 目標檔名（選填，預設沿用來源）
 */
@Schema(description = "複製既有檔案請求（未填欄位皆自動沿用來源檔案屬性）")
public record CloneFileResource(
        @Schema(description = "目標租戶識別碼", example = "tenant-b")
        String targetTenantId,

        @Schema(description = "目標 Bucket 名稱", example = "s3-clone-bucket")
        String targetBucket,

        @Schema(description = "複製後的目標檔名", example = "report-2026-copy.pdf")
        String targetFileName
) {
}
