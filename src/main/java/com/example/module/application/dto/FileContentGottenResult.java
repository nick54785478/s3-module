package com.example.module.application.dto;

import java.io.InputStream;

/**
 * 檔案內容下載結果 DTO (Application Layer - DTO)。
 * <p>
 * 嚴格作為純資料載體，封裝檔案中繼資料與底層內容資料流，供表現層串流輸出給客戶端。
 *
 * @param metadata 檔案中繼資料
 * @param content  檔案內容資料流（由呼叫端負責關閉）
 */
public record FileContentGottenResult(
        FileGottenResult metadata,
        InputStream content
) {
}
