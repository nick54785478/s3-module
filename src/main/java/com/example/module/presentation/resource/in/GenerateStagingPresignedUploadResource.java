package com.example.module.presentation.resource.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * 兩段式上傳（階段一）申請暫存區預簽名上傳連結請求載體 (Presentation Layer - Request Resource)。
 * <p>
 * 嚴格作為純資料載體，不包含任何轉換邏輯；目標 Bucket 由應用層統一導向暫存區（{@code s3.temp-bucket}），
 * 不開放前端自行指定正式區 Bucket。
 *
 * @param tenantId         所屬租戶識別碼（選填，未填預設 {@code default}）
 * @param originalFileName 原始檔案名稱（必填）
 * @param contentType      預期檔案 MIME 類型（選填）
 * @param expiryMinutes    預簽名有效分鐘數（1 ~ 1440，未填預設 15）
 */
@Schema(description = "兩段式檔案上傳階段一：申請暫存區（Temp Bucket）預簽名 PUT 網址請求")
public record GenerateStagingPresignedUploadResource(
        @Schema(description = "所屬租戶識別碼（未填預設為 default）", example = "tenant-a")
        String tenantId,

        @Schema(description = "原始檔案名稱", example = "contract-2026.pdf", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "originalFileName 不可為空")
        String originalFileName,

        @Schema(description = "預期檔案 MIME 類型", example = "application/pdf")
        String contentType,

        @Schema(description = "預簽名網址有效時長（分鐘，範圍 1 ~ 1440，預設 15）", example = "15", minimum = "1", maximum = "1440")
        @Min(value = 1, message = "expiryMinutes 至少為 1 分鐘")
        @Max(value = 1440, message = "expiryMinutes 不可超過 1440 分鐘")
        Integer expiryMinutes
) {
}
