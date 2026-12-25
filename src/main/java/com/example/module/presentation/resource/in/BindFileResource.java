package com.example.module.presentation.resource.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;

/**
 * 兩段式上傳（階段二）檔案正式綁定請求載體 (Presentation Layer - Request Resource)。
 * <p>
 * 嚴格作為純資料載體，不包含任何轉換邏輯；用於業務表單提交時觸發暫存區至正式區的跨桶搬遷與啟用。
 *
 * @param tenantId      請求方租戶識別碼（選填；若有傳入將核對暫存檔歸屬以防止越權綁定）
 * @param targetBucket  目標正式區 Bucket 名稱（選填；未填時採用 {@code s3.formal-bucket}）
 * @param contentLength 實際上傳檔案位元組長度（選填）
 */
@Schema(description = "兩段式檔案上傳階段二：正式綁定並由暫存區搬遷至正式區請求")
public record BindFileResource(
        @Schema(description = "請求方租戶識別碼（選填；有填時須與暫存檔所屬租戶相符）", example = "tenant-a")
        String tenantId,

        @Schema(description = "目標正式區 Bucket 名稱（選填，未填採用 s3.formal-bucket 設定值 s3-test-bucket；須先手動建立）", example = "s3-test-bucket")
        String targetBucket,

        @Schema(description = "實際上傳完成的檔案位元組長度（選填）", example = "204800", minimum = "0")
        @Min(value = 0, message = "contentLength 不可小於 0")
        Long contentLength
) {
}
