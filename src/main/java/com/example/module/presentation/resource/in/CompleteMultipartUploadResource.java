package com.example.module.presentation.resource.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import java.util.Map;

/**
 * 完成分段上傳合併請求載體 (Presentation Layer - Request Resource)。
 *
 * @param partETags     各分段序號與 ETag 對應表（必填，不可為空）
 * @param contentLength 合併後檔案總位元組大小（選填）
 */
@Schema(description = "合併所有分段並完成大檔案上傳請求")
public record CompleteMultipartUploadResource(
                @Schema(description = "各分段序號（1 ~ 10000）與對應 ETag 的對應表", example = "{\"1\":\"\\\"d41d8cd98f00b204e9800998ecf8427e\\\"\",\"2\":\"\\\"098f6bcd4621d373cade4e832627b4f6\\\"\"}", requiredMode = Schema.RequiredMode.REQUIRED) @NotEmpty(message = "partETags 不可為空") Map<Integer, String> partETags,

                @Schema(description = "合併後檔案總位元組長度", example = "104857600", minimum = "0") @Min(value = 0, message = "contentLength 不可小於 0") Long contentLength) {
}
