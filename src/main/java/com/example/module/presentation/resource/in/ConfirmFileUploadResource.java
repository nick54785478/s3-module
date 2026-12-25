package com.example.module.presentation.resource.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;

/**
 * 確認預簽名上傳完成請求載體 (Presentation Layer - Request Resource)。
 *
 * @param contentLength 實際上傳檔案大小（位元組，選填）
 */
@Schema(description = "確認預簽名直傳完成請求")
public record ConfirmFileUploadResource(
        @Schema(description = "實際上傳完成的檔案位元組長度", example = "204800", minimum = "0")
        @Min(value = 0, message = "contentLength 不可小於 0")
        Long contentLength
) {
}
