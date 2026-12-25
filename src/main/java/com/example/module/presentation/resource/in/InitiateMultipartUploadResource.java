package com.example.module.presentation.resource.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

/**
 * 初始化分段上傳請求載體 (Presentation Layer - Request Resource)。
 *
 * @param tenantId         所屬租戶識別碼（選填）
 * @param bucket           目標 Bucket 名稱（選填，預設使用系統配置）
 * @param originalFileName 原始檔案名稱（必填）
 * @param contentType      MIME 類型（選填）
 */
@Schema(description = "初始化大檔案分段上傳請求")
public record InitiateMultipartUploadResource(
                @Schema(description = "所屬租戶識別碼（未填預設為 default）", example = "tenant-a") String tenantId,

                @Schema(description = "目標 Bucket 名稱（選填，未填時採用 s3.default-bucket 設定值 s3-test-bucket；須先手動建立）", example = "s3-test-bucket") String bucket,

                @Schema(description = "原始檔案名稱", example = "backup-2026.tar.gz", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank(message = "originalFileName 不可為空") String originalFileName,

                @Schema(description = "檔案 MIME 類型", example = "application/gzip") String contentType) {
}
