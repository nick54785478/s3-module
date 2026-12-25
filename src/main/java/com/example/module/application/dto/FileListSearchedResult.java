package com.example.module.application.dto;

import java.util.List;

/**
 * 物件分頁查詢結果 DTO (Application Layer - DTO)。
 * <p>
 * 嚴格作為純資料載體，封裝單頁物件鍵值清單、最後一筆游標鍵值與是否尚有後續頁面資訊。
 *
 * @param fileKeys 該分頁取得的物件 Key 清單
 * @param lastKey  該分頁最後一筆物件的 Key（可作為下一頁的 {@code startAfter} 游標；若無資料則為 null）
 * @param hasMore  是否仍有下一頁資料
 */
public record FileListSearchedResult(
                List<String> fileKeys,
                String lastKey,
                boolean hasMore) {
}
