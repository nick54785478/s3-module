package com.example.module.application.port.in;

import com.example.module.application.dto.FileContentGottenResult;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.query.GetFileQuery;
import com.example.module.application.query.ListFilesQuery;

/**
 * 查詢、下載與列舉檔案 Inbound Port (Application Layer - UseCase)。
 */
public interface GetFileUseCase {

    /**
     * 依檔案識別碼查詢檔案中繼資料。
     *
     * @param query 查詢條件
     * @return 檔案中繼資料結果
     */
    FileGottenResult getFileMetadata(GetFileQuery query);

    /**
     * 依檔案識別碼取得檔案中繼資料與底層內容資料流。
     *
     * @param query 查詢條件
     * @return 包含中繼資料與 {@code InputStream} 的下載結果
     */
    FileContentGottenResult downloadFile(GetFileQuery query);

    /**
     * 分頁列舉目標 Bucket 下符合前綴的檔案鍵值。
     *
     * @param query 分頁查詢條件
     * @return 分頁列舉結果
     */
    FileListSearchedResult listFiles(ListFilesQuery query);
}
